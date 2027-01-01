package com.example.mangasync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

object TcpSyncManager {
    const val PORT = 8888
    private const val MSG_TAP = "TAP"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val writeExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val statusListeners = CopyOnWriteArraySet<(Boolean, String) -> Unit>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var writer: BufferedWriter? = null

    @Volatile
    private var workerThread: Thread? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var statusDetail: String = "Idle"
        private set

    fun addStatusListener(listener: (Boolean, String) -> Unit) {
        statusListeners.add(listener)
        mainHandler.post { listener(isConnected, statusDetail) }
    }

    fun removeStatusListener(listener: (Boolean, String) -> Unit) {
        statusListeners.remove(listener)
    }

    private fun notifyStatus(connected: Boolean, detail: String) {
        isConnected = connected
        statusDetail = detail
        mainHandler.post {
            for (listener in statusListeners) {
                listener(connected, detail)
            }
        }
    }

    fun startServer() {
        disconnectInternal(notify = false)
        notifyStatus(false, "Starting server on port $PORT...")

        workerThread = Thread {
            try {
                val srv = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(PORT))
                }
                serverSocket = srv
                notifyStatus(false, "Listening on port $PORT (Waiting for client...)")

                val client = srv.accept()
                try {
                    srv.close()
                } catch (_: Exception) {
                }
                serverSocket = null

                handleConnectedSocket(client, "Connected to client ${client.inetAddress.hostAddress}")
            } catch (e: Exception) {
                if (!Thread.currentThread().isInterrupted) {
                    notifyStatus(false, "Server stopped: ${e.message ?: "Error"}")
                }
            }
        }.apply {
            name = "MangaSync-Server"
            start()
        }
    }

    fun connectToHost(hostIp: String) {
        disconnectInternal(notify = false)
        notifyStatus(false, "Connecting to $hostIp:$PORT...")

        workerThread = Thread {
            try {
                val socket = Socket()
                socket.connect(InetSocketAddress(hostIp, PORT), 5000)
                handleConnectedSocket(socket, "Connected to host $hostIp")
            } catch (e: Exception) {
                notifyStatus(false, "Connection failed: ${e.message ?: "Unreachable"}")
            }
        }.apply {
            name = "MangaSync-Client"
            start()
        }
    }

    fun sendTap() {
        val currentWriter = writer ?: return
        writeExecutor.execute {
            try {
                currentWriter.write(MSG_TAP)
                currentWriter.newLine()
                currentWriter.flush()
            } catch (e: Exception) {
                disconnectInternal(notify = true, detail = "Connection lost")
            }
        }
    }

    fun disconnect() {
        disconnectInternal(notify = true, detail = "Disconnected by user")
    }

    private fun handleConnectedSocket(socket: Socket, connectedMessage: String) {
        socket.tcpNoDelay = true
        activeSocket = socket
        writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))

        notifyStatus(true, connectedMessage)

        try {
            while (!Thread.currentThread().isInterrupted) {
                val line = reader.readLine() ?: break
                if (line.trim() == MSG_TAP) {
                    // Trigger notification for Samsung Modes & Routines
                    FloatingDotService.instance?.triggerRoutineNotification()
                    // Also keep accessibility tap as backup
                    RemoteClickAccessibilityService.instance?.performDotTap()
                }
            }
        } catch (_: Exception) {
        } finally {
            disconnectInternal(notify = true, detail = "Peer disconnected")
        }
    }

    private fun disconnectInternal(notify: Boolean, detail: String = "Disconnected") {
        workerThread?.interrupt()
        workerThread = null

        try {
            writer?.close()
        } catch (_: Exception) {
        }
        writer = null

        try {
            activeSocket?.close()
        } catch (_: Exception) {
        }
        activeSocket = null

        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null

        if (notify) {
            notifyStatus(false, detail)
        }
    }
}

class FloatingDotService : Service() {

    companion object {
        private const val CHANNEL_ID = "manga_sync_overlay_channel"
        private const val TRIGGER_CHANNEL_ID = "manga_sync_trigger_channel"
        private const val NOTIFICATION_ID = 101
        private const val TRIGGER_NOTIFICATION_ID = 202

        @Volatile
        var instance: FloatingDotService? = null
            private set
    }

    private var windowManager: WindowManager? = null
    private var dotView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        instance = this
        startAsForeground()

        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }

        setupFloatingDot()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        dotView?.let { view ->
            if (view.isAttachedToWindow) {
                try {
                    windowManager?.removeViewImmediate(view)
                } catch (_: Exception) {
                }
            }
        }
        dotView = null
        layoutParams = null
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val nm = getSystemService(NotificationManager::class.java)

        val channel = NotificationChannel(
            CHANNEL_ID,
            "MangaSync Floating Dot",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        // Default importance channel (silent, no sound/vibration) so Samsung Routines detects it immediately
        val triggerChannel = NotificationChannel(
            TRIGGER_CHANNEL_ID,
            "MangaSync Routine Trigger",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(triggerChannel)

        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("MangaSync Active")
            .setContentText("Floating tap sync dot is running")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    fun triggerRoutineNotification() {
        mainHandler.post {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val triggerNotif = Notification.Builder(this, TRIGGER_CHANNEL_ID)
                .setContentTitle("MangaSync")
                .setContentText("NEXT_PAGE")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setAutoCancel(true)
                .build()

            nm.notify(TRIGGER_NOTIFICATION_ID, triggerNotif)

            // Auto-dismiss notification after 400ms so notification panel stays clean
            mainHandler.postDelayed({
                try {
                    nm.cancel(TRIGGER_NOTIFICATION_ID)
                } catch (_: Exception) {
                }
            }, 400L)
        }
    }

    private fun setupFloatingDot() {
        val wm = getSystemService(WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val density = resources.displayMetrics.density
        val dotSizePx = (48 * density).roundToInt()
        val borderPx = (2 * density).roundToInt().coerceAtLeast(1)

        val dotBackground = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(115, 33, 150, 243))
            setStroke(borderPx, Color.argb(230, 255, 255, 255))
        }

        val view = View(this).apply {
            background = dotBackground
        }

        val params = WindowManager.LayoutParams(
            dotSizePx,
            dotSizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (resources.displayMetrics.widthPixels * 0.75f).roundToInt()
            y = (resources.displayMetrics.heightPixels * 0.5f).roundToInt()
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        view.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isDragging = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isDragging = false
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - initialTouchX
                        val dy = event.rawY - initialTouchY
                        if (!isDragging && (dx * dx + dy * dy) > touchSlop * touchSlop) {
                            isDragging = true
                        }
                        if (isDragging) {
                            val maxX = (resources.displayMetrics.widthPixels - dotSizePx).coerceAtLeast(0)
                            val maxY = (resources.displayMetrics.heightPixels - dotSizePx).coerceAtLeast(0)
                            params.x = (initialX + dx).roundToInt().coerceIn(0, maxX)
                            params.y = (initialY + dy).roundToInt().coerceIn(0, maxY)
                            wm.updateViewLayout(v, params)
                        }
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (!isDragging) {
                            TcpSyncManager.sendTap()
                            RemoteClickAccessibilityService.instance?.performDotTap()
                        }
                        return true
                    }
                }
                return false
            }
        })

        wm.addView(view, params)
        dotView = view
        layoutParams = params
    }

    fun getDotCenterOnScreen(): Pair<Float, Float>? {
        val view = dotView ?: return null
        if (!view.isAttachedToWindow) return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        val centerX = location[0] + view.width / 2f
        val centerY = location[1] + view.height / 2f
        return Pair(centerX, centerY)
    }

    fun detachDotTemporarily(detach: Boolean) {
        val view = dotView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        try {
            if (detach && view.isAttachedToWindow) {
                wm.removeViewImmediate(view)
            } else if (!detach && !view.isAttachedToWindow) {
                wm.addView(view, params)
            }
        } catch (_: Exception) {
        }
    }
}
