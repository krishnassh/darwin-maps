package com.darwinmaps.app

import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** The host in the addresses server/ gives the map. Nothing by this name is on the network. */
private const val SERVER_HOST = "darwin.internal"

/**
 * MapLibre's HTTP client. It answers requests for the embedded server through [send], so
 * the server needs no port; everything else goes to the network as usual.
 */
fun mapHttpClient(send: suspend (String) -> Answer): OkHttpClient = OkHttpClient.Builder()
    // As many tiles at once as MapLibre's own client asks for.
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = 20 })
    .addInterceptor(PipeInterceptor(send))
    .build()

private class PipeInterceptor(private val send: suspend (String) -> Answer) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (url.host != SERVER_HOST) return chain.proceed(request)

        val target = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        // This is one of MapLibre's network threads, which may block.
        val answer = runBlocking {
            val reply = async { send(target) }
            // MapLibre cancels tiles that have gone off the screen; they must not keep
            // those still on it waiting.
            while (!reply.isCompleted) {
                if (chain.call().isCanceled()) {
                    reply.cancel()
                    throw IOException("The map no longer wants this")
                }
                withTimeoutOrNull(50) { reply.join() }
            }
            reply.await()
        }
        // Tiles are binary, so they come through the pipe as base64.
        val path = url.encodedPath
        val binary = when {
            path.startsWith("/v1/tiles/") -> "application/vnd.mapbox-vector-tile"
            path.startsWith("/v1/raster/") && "/imagery/" in path -> "image/jpeg"
            path.startsWith("/v1/raster/") -> "image/png"
            else -> null
        }
        val tile = binary != null && answer.status == 200
        val body =
            if (!tile) answer.body.toByteArray()
            else try {
                Base64.getDecoder().decode(answer.body)
            } catch (e: IllegalArgumentException) {
                throw IOException("The maps server sent a damaged tile", e)
            }
        val type = if (tile) binary!! else "application/json"
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(answer.status)
            .message("From the maps server")
            // MapLibre keeps tiles on the phone for 30 days, so places seen before show at once.
            .header("Cache-Control", if (tile) "max-age=2592000" else "no-cache")
            .body(body.toResponseBody(type.toMediaType()))
            .build()
    }
}
