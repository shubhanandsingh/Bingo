package com.bingolan.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class BingoServerService : Service() {

    companion object {
        const val PORT = 8080
        const val CHANNEL_ID = "bingo_lan_server"
        const val NOTIF_ID = 1001

        @Volatile
        var isRunning = false
            private set

        fun getLanIpAddress(): String {
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
                val candidates = mutableListOf<Pair<Int, String>>()
                for (ni in interfaces) {
                    if (!ni.isUp || ni.isLoopback) continue
                    val name = ni.name.lowercase()
                    for (addr in ni.inetAddresses) {
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            val priority = when {
                                name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan") -> 1
                                ip.startsWith("192.168.") -> 2
                                ip.startsWith("10.") -> 3
                                else -> 4
                            }
                            candidates.add(priority to ip)
                        }
                    }
                }
                if (candidates.isNotEmpty()) {
                    return candidates.minBy { it.first }.second
                }
            } catch (_: Exception) {
            }
            return "127.0.0.1"
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: EmbeddedServer<*, *>? = null
    private val room = BingoRoom()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = "http://${getLanIpAddress()}:$PORT"
        startForeground(NOTIF_ID, buildNotification(url))

        if (!isRunning) {
            startServer()
        }
        return START_STICKY
    }

    private fun startServer() {
        val htmlContent = assets.open("index.html").bufferedReader().use { it.readText() }

        serviceScope.launch {
            try {
                server = embeddedServer(CIO, port = PORT, host = "0.0.0.0") {
                    install(WebSockets) {
                        pingPeriod = 15.seconds
                        timeout = 30.seconds
                        maxFrameSize = Long.MAX_VALUE
                        masking = false
                    }
                    routing {
                        get("/") {
                            call.response.header(
                                HttpHeaders.CacheControl,
                                "no-store, no-cache, must-revalidate"
                            )
                            call.respondText(htmlContent, ContentType.Text.Html)
                        }
                        webSocket("/ws") {
                            val pid = UUID.randomUUID().toString().substring(0, 8)
                            try {
                                for (frame in incoming) {
                                    if (frame !is Frame.Text) continue
                                    val data = try {
                                        JSONObject(frame.readText())
                                    } catch (_: Exception) {
                                        continue
                                    }

                                    when (data.optString("type")) {
                                        "join" -> {
                                            room.addPlayer(
                                                pid = pid,
                                                ws = this,
                                                name = data.optString("name", "Player"),
                                                color = data.optString("color", "#38bdf8")
                                            )
                                            val initMsg = JSONObject().apply {
                                                put("type", "init")
                                                put("id", pid)
                                            }
                                            send(initMsg.toString())
                                            room.broadcast()
                                        }
                                        "set_grid_size" -> {
                                            val size = if (data.has("grid_size")) data.optInt("grid_size", -1) else null
                                            if (room.setGridSize(pid, size)) {
                                                room.broadcast()
                                            }
                                        }
                                        "ready" -> {
                                            val arr = data.optJSONArray("board")
                                            val board = if (arr != null) {
                                                (0 until arr.length()).map { arr.optInt(it, -1) }
                                            } else null
                                            room.setReady(pid, board)
                                            room.broadcast()
                                        }
                                        "unready" -> {
                                            room.setUnready(pid)
                                            room.broadcast()
                                        }
                                        "pick_number" -> {
                                            val num = if (data.has("number")) data.optInt("number", -1) else null
                                            if (room.pickNumber(pid, num)) {
                                                room.broadcast()
                                            }
                                        }
                                        "new_round" -> {
                                            if (room.newRoundIfFinished()) {
                                                room.broadcast()
                                            }
                                        }
                                    }
                                }
                            } finally {
                                if (room.removePlayer(pid)) {
                                    room.broadcast()
                                }
                            }
                        }
                    }
                }.start(wait = false)
                isRunning = true
            } catch (e: Exception) {
                e.printStackTrace()
                isRunning = false
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Bingo LAN Server",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(url: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Bingo LAN Server Running")
            .setContentText("Friends join at: $url")
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        server?.stop(500, 1000)
        serviceScope.cancel()
        super.onDestroy()
    }
}
