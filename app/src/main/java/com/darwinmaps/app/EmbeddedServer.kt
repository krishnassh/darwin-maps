package com.darwinmaps.app

import android.content.Context
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/**
 * Runs the Go server in server/, which the build puts in the APK among the native libraries,
 * the one place an app may execute its own files from. It opens no port: only this process,
 * which holds its input and output, can reach it.
 */
object EmbeddedServer {
    private var process: Process? = null
    private var pipe: ServerPipe? = null

    /** The pipe to the server, starting it first if it isn't running. */
    @Synchronized
    fun connect(context: Context): ServerPipe {
        pipe?.let { if (!it.closed && process?.isAlive == true) return it }
        process?.destroy()
        val binary = File(context.applicationInfo.nativeLibraryDir, "libserver.so")
        // It exits by itself when this process ends and its input closes.
        val started = ProcessBuilder(binary.path)
            .apply { environment()["EMBEDDED"] = "1" }
            .start()
        // Its log must be read, or it would stall once the pipe filled up.
        thread(isDaemon = true) {
            runCatching {
                started.errorStream.bufferedReader().forEachLine { Log.i("MapsServer", it) }
            }
        }
        process = started
        return ServerPipe(started.inputStream, started.outputStream).also { pipe = it }
    }
}
