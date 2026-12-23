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
import java.util.Locale
import java.util.concurrent.TimeUnit

class BtcMonitorService : Service(), TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private val alertEngine = PriceAlertEngine()
    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .build()
    private var webSocket: WebSocket? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isRunning = false

    companion object {
        const val CHANNEL_MONITOR = "btc_monitor_channel"
        const val CHANNEL_ALERT = "btc_alert_channel"
        const val NOTIF_ID_MONITOR = 1
        // WebSocket Binance Futures USD-M (Last Price)
        private const val BINANCE_FUTURES_LAST_PRICE_URL =
            "wss://fstream.binance.com/ws/btcusdt@miniTicker"

        var currentPriceText: String = "Đang kết nối..."
        var onPriceUpdated: ((String) -> Unit)? = null
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isRunning) {
            isRunning = true
            startForeground(
                NOTIF_ID_MONITOR,
                buildMonitorNotification("Đang kết nối Binance Futures...")
            )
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
        val request = Request.Builder()
            .url(BINANCE_FUTURES_LAST_PRICE_URL)
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    // Field "c" là Last Price (giá khớp gần nhất) trên @miniTicker
                    val lastPrice = json.getString("c").toDouble()
                    handleNewPrice(lastPrice)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (isRunning) {
                    mainHandler.postDelayed({ connectWebSocket() }, 5000)
                }
            }
        })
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
        mainHandler.removeCallbacksAndMessages(null)
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
