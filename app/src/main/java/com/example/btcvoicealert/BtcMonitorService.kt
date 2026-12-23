package com.example.btcvoicealert

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class BtcMonitorService : Service(), TextToSpeech.OnInitListener {

    data class DebugSnapshot(
        val service: String,
        val socket: String,
        val lastMessage: String,
        val lastPrice: String,
        val lastError: String,
        val retry: String
    )

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private val alertEngine = PriceAlertEngine()
    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .build()
    private var webSocket: WebSocket? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isRunning = false
    private var serviceState = "Chưa chạy"
    private var socketState = "Chưa kết nối"
    private var lastMessageTime = "Chưa nhận"
    private var lastMessagePrice = "—"
    private var lastError = "Không có"
    private var retryState = "—"

    companion object {
        const val CHANNEL_MONITOR = "btc_monitor_channel"
        const val CHANNEL_ALERT = "btc_alert_channel"
        const val NOTIF_ID_MONITOR = 1
        private const val RECONNECT_DELAY_MS = 5000L
        private const val BINANCE_FUTURES_LAST_PRICE_URL =
            "wss://fstream.binance.com/ws/btcusdt@miniTicker"

        var currentPriceText: String = "Đang kết nối..."
        var onPriceUpdated: ((String) -> Unit)? = null
        @Volatile
        var debugSnapshot = DebugSnapshot(
            service = "Chưa chạy",
            socket = "Chưa kết nối",
            lastMessage = "Chưa nhận",
            lastPrice = "—",
            lastError = "Không có",
            retry = "—"
        )
        var onDebugUpdated: ((DebugSnapshot) -> Unit)? = null
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            isRunning = true
            serviceState = "Đang chạy"
            startForeground(
                NOTIF_ID_MONITOR,
                buildMonitorNotification("Đang kết nối Binance Futures...")
            )
            publishDebugStatus()
            connectWebSocket()
        }
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("vi", "VN"))
            isTtsReady = result != TextToSpeech.LANG_MISSING_DATA &&
                    result != TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    private fun connectWebSocket() {
        if (!isRunning) return
        socketState = "Đang kết nối"
        retryState = "—"
        publishDebugStatus()

        val request = Request.Builder()
            .url(BINANCE_FUTURES_LAST_PRICE_URL)
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isRunning) return
                socketState = "Đã kết nối; chờ dữ liệu"
                lastError = "Không có"
                publishDebugStatus()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val lastPrice = json.getString("c").toDouble()
                    lastMessageTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    lastMessagePrice = String.format(Locale.US, "$%,.1f", lastPrice)
                    socketState = "Đang nhận dữ liệu"
                    lastError = "Không có"
                    retryState = "—"
                    publishDebugStatus()
                    handleNewPrice(lastPrice)
                } catch (e: Exception) {
                    lastError = "Lỗi xử lý dữ liệu: ${e.message ?: e.javaClass.simpleName}"
                    publishDebugStatus()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val responseInfo = response?.let { " (HTTP ${it.code})" } ?: ""
                scheduleReconnect("${t.message ?: t.javaClass.simpleName}$responseInfo")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scheduleReconnect("WebSocket đóng ($code): ${reason.ifBlank { "không có lý do" }}")
            }
        })
    }

    private fun scheduleReconnect(error: String) {
        if (!isRunning) return
        socketState = "Mất kết nối"
        lastError = error
        retryState = "Thử lại sau 5 giây"
        publishDebugStatus()
        mainHandler.postDelayed({
            if (isRunning) {
                retryState = "Đang thử lại"
                publishDebugStatus()
                connectWebSocket()
            }
        }, RECONNECT_DELAY_MS)
    }

    private fun publishDebugStatus() {
        val snapshot = DebugSnapshot(
            service = serviceState,
            socket = socketState,
            lastMessage = lastMessageTime,
            lastPrice = lastMessagePrice,
            lastError = lastError,
            retry = retryState
        )
        debugSnapshot = snapshot
        mainHandler.post { onDebugUpdated?.invoke(snapshot) }
    }

    private fun handleNewPrice(price: Double) {
        val formattedPrice = String.format(Locale.US, "%,.1f", price)
        currentPriceText = "$$formattedPrice"

        mainHandler.post {
            onPriceUpdated?.invoke(currentPriceText)
        }

        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID_MONITOR, buildMonitorNotification("BTC Futures: $$formattedPrice"))

        val milestone = alertEngine.processPrice(price)
        if (milestone != null) {
            triggerAlert(milestone)
        }
    }

    private fun triggerAlert(milestone: Int) {
        val formattedMilestone = String.format(Locale.US, "%,d", milestone)
        val message = "Bitcoin đã chạm mốc $formattedMilestone đô la"

        if (isTtsReady) {
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "BTC_$milestone")
        }

        val nm = getSystemService(NotificationManager::class.java)
        val alertNotif = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("BTC Futures Chạm $$formattedMilestone")
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        nm.notify(milestone, alertNotif)
    }

    private fun buildMonitorNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_MONITOR)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Theo dõi BTC Futures (Last Price)")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            val monitorChannel = NotificationChannel(
                CHANNEL_MONITOR, "Trạng thái theo dõi BTC", NotificationManager.IMPORTANCE_LOW
            )
            val alertChannel = NotificationChannel(
                CHANNEL_ALERT, "Cảnh báo mốc giá BTC", NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(monitorChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    override fun onDestroy() {
        isRunning = false
        webSocket?.close(1000, "Service stopped")
        serviceState = "Đã dừng"
        socketState = "Đã ngắt"
        retryState = "—"
        val stoppedSnapshot = DebugSnapshot(
            service = serviceState,
            socket = socketState,
            lastMessage = lastMessageTime,
            lastPrice = lastMessagePrice,
            lastError = lastError,
            retry = retryState
        )
        debugSnapshot = stoppedSnapshot
        onDebugUpdated?.invoke(stoppedSnapshot)
        mainHandler.removeCallbacksAndMessages(null)
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
