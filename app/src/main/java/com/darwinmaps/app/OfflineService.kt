package com.darwinmaps.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import com.darwinmaps.app.apple.AppleTiles
import com.darwinmaps.app.apple.network
import com.darwinmaps.app.map.Kind
import com.darwinmaps.app.map.Offline
import com.darwinmaps.app.map.TileKey
import com.darwinmaps.app.map.TileNames
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher

/** The one list of maps on the phone, which outlives the screen. */
object OfflineLibrary {
    private var made: OfflineMaps? = null

    /** For the main thread. */
    fun of(context: Context): OfflineMaps = made ?: run {
        val app = context.applicationContext
        // Tiles for the screen must not wait behind those to be kept, nor share a connection with them.
        val apple = AppleTiles(network.newBuilder().connectionPool(ConnectionPool()).callTimeout(60, TimeUnit.SECONDS)
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = Throttle.MOST }).build(),
            Locale.getDefault().toLanguageTag())
        val source = object : OfflineSource {
            override suspend fun tile(key: TileKey) = apple.vector(key.kind.path, key.dark, key.z, key.x, key.y)
            override suspend fun picture(name: String, dark: Boolean) = apple.picture(name, dark)
            override fun pictures(kind: Kind, tile: ByteArray) = TileNames.pictures(kind.ordinal, tile)?.toList().orEmpty()
        }
        OfflineMaps(Offline(app.filesDir.resolve("offline")), source, CoroutineScope(SupervisorJob() + Dispatchers.Main)).also {
            it.onWork = {
                try {
                    app.startForegroundService(Intent(app, OfflineService::class.java))
                } catch (e: IllegalStateException) {
                    // Android doesn't allow it just now. It goes on for as long as the app is open.
                }
            }
            made = it
        }
    }
}

/** Keeps the app running while maps are being fetched, and says how far they are. */
class OfflineService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watching = false
    /** Keeps the phone from dozing off with the screen dark, which would all but stop the download. */
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "darwinmaps:offline")
            .apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val maps = OfflineLibrary.of(this)
        if (intent?.action == PAUSE) maps.pauseAll()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Map downloads", NotificationManager.IMPORTANCE_LOW))
        val first = notice(maps.current)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, first, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(ID, first)
        } catch (e: IllegalStateException) {
            // Android 15 refuses once the day's hours are used up. The download goes on while the app is open.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!watching) {
            watching = true
            scope.launch {
                while (maps.busy) {
                    // Runs out by itself, should this ever be stuck.
                    awake.acquire(60_000)
                    getSystemService(NotificationManager::class.java).notify(ID, notice(maps.current))
                    delay(1_000)
                }
                watching = false
                awake.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun notice(map: OfflineMap?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val pause = PendingIntent.getService(this, 1, Intent(this, OfflineService::class.java).setAction(PAUSE),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (map == null) "Downloading maps" else "Downloading ${map.kept.area.name}")
            .setContentText(if (map == null) "" else "${(map.part * 100).toInt()}% · ${formatBytes(map.bytes)}")
            .setProgress(1000, ((map?.part ?: 0f) * 1000).toInt(), map == null)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Pause", pause).build()).build()
    }

    /** Android 15 allows this for six hours a day. */
    override fun onTimeout(startId: Int, type: Int) {
        OfflineLibrary.of(this).pauseAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        awake.release()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "offline"
        const val PAUSE = "pause"
        const val ID = 7
    }
}
