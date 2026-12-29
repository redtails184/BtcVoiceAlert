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
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class BtcMonitorService : Service(), TextToSpeech.OnInitListener {

    data class DebugSnapshot(
        val service: String,
        val socket: String,
        val dataSource: String,
        val lastMessage: String,
        val lastPrice: String,
        val lastError: String,
        val retry: String,
        val voice: String
    )

    private data class PendingSpeech(
        val message: String,
        val label: String,
        val retries: Int = 0
    )

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var ttsInitAttempts = 0
    private val speechQueue = ArrayDeque<PendingSpeech>()
    private var currentSpeech: PendingSpeech? = null
    private var currentUtteranceId: String? = null
    private var speechStarted = false
    private var speechSequence = 0L
    private var speechTimeout: Runnable? = null
    private var voiceState = "Đang khởi tạo bộ đọc"
    private var hourlyAnnouncementsEnabled = false
    private var lastHourlyAnnouncementKey: String? = null
    private val alertEngine = PriceAlertEngine()
    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .build()
    private var webSocket: WebSocket? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isRunning = false
    private var restRequestInFlight = false
    private var lastWebSocketMessageAt = 0L
    private var serviceState = "Chưa chạy"
    private var socketState = "Chưa kết nối"
    private var dataSourceState = "Chưa có dữ liệu"
    private var lastMessageTime = "Chưa nhận"
    private var lastMessagePrice = "—"
    private var lastError = "Không có"
    private var retryState = "—"

    private val hourlyAnnouncementRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || !hourlyAnnouncementsEnabled) return

            val now = Calendar.getInstance()
            if (now.get(Calendar.MINUTE) == 0) {
                val hourKey = String.format(
                    Locale.US,
                    "%04d-%03d-%02d-%02d",
                    now.get(Calendar.YEAR),
                    now.get(Calendar.DAY_OF_YEAR),
                    now.get(Calendar.HOUR_OF_DAY),
                    now.get(Calendar.ERA)
                )
                if (hourKey != lastHourlyAnnouncementKey) {
                    lastHourlyAnnouncementKey = hourKey
                    val hour = now.get(Calendar.HOUR_OF_DAY)
                    enqueueSpeech("Bây giờ là $hour giờ", "giờ tròn $hour giờ")
                }
            }
            scheduleNextHourlyCheck()
        }
    }

    private val restFallbackRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            val websocketIsStale = lastWebSocketMessageAt == 0L ||
                    System.currentTimeMillis() - lastWebSocketMessageAt >= WEBSOCKET_STALE_AFTER_MS
            if (websocketIsStale) {
                if (lastWebSocketMessageAt == 0L && socketState == "Đã kết nối; chờ dữ liệu") {
                    socketState = "WebSocket mở nhưng chưa có dữ liệu"
                    retryState = "Đang dùng REST dự phòng"
                    publishDebugStatus()
                } else if (lastWebSocketMessageAt > 0L) {
                    socketState = "WebSocket im lặng; dùng REST dự phòng"
                    retryState = "Đang dùng REST dự phòng"
                    publishDebugStatus()
                }
                pollRestPrice()
            }
            mainHandler.postDelayed(this, REST_POLL_INTERVAL_MS)
        }
    }

    companion object {
        const val PREFERENCES_NAME = "btc_voice_alert_preferences"
        const val PREFERENCE_HOURLY_ANNOUNCEMENTS = "hourly_announcements_enabled"
        const val CHANNEL_MONITOR = "btc_monitor_channel"
        const val NOTIF_ID_MONITOR = 1
        private const val RECONNECT_DELAY_MS = 5000L
        private const val REST_POLL_INTERVAL_MS = 1000L
        private const val WEBSOCKET_STALE_AFTER_MS = 3000L
        private const val SPEECH_START_TIMEOUT_MS = 10000L
        private const val SPEECH_RETRY_DELAY_MS = 1000L
        private const val MAX_SPEECH_RETRIES = 1
        private const val HOURLY_CHECK_INTERVAL_MS = 15000L
        private const val BINANCE_FUTURES_LAST_PRICE_URL =
            "wss://fstream.binance.com/ws/btcusdt@miniTicker"
        private const val BINANCE_FUTURES_REST_PRICE_URL =
            "https://fapi.binance.com/fapi/v1/ticker/price?symbol=BTCUSDT"

        var currentPriceText: String = "Đang kết nối..."
        var onPriceUpdated: ((String) -> Unit)? = null
        var onHourlyAnnouncementsChanged: ((Boolean) -> Unit)? = null
        @Volatile
        var debugSnapshot = DebugSnapshot(
            service = "Chưa chạy",
            socket = "Chưa kết nối",
            dataSource = "Chưa có dữ liệu",
            lastMessage = "Chưa nhận",
            lastPrice = "—",
            lastError = "Không có",
            retry = "—",
            voice = "Chưa khởi tạo"
        )
        var onDebugUpdated: ((DebugSnapshot) -> Unit)? = null
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        hourlyAnnouncementsEnabled = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
            .getBoolean(PREFERENCE_HOURLY_ANNOUNCEMENTS, false)
        onHourlyAnnouncementsChanged = ::setHourlyAnnouncementsEnabled
        initializeTts()
    }

    private fun initializeTts() {
        ttsInitAttempts++
        voiceState = "Đang khởi tạo bộ đọc ($ttsInitAttempts/2)"
        publishDebugStatus()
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
            mainHandler.postDelayed(restFallbackRunnable, REST_POLL_INTERVAL_MS)
            scheduleNextHourlyCheck()
        }
        return START_STICKY
    }

    private fun setHourlyAnnouncementsEnabled(enabled: Boolean) {
        hourlyAnnouncementsEnabled = enabled
        mainHandler.removeCallbacks(hourlyAnnouncementRunnable)
        if (enabled && isRunning) {
            scheduleNextHourlyCheck()
        }
    }

    private fun scheduleNextHourlyCheck() {
        mainHandler.removeCallbacks(hourlyAnnouncementRunnable)
        if (!isRunning || !hourlyAnnouncementsEnabled) return

        val now = Calendar.getInstance()
        val nextHour = (now.clone() as Calendar).apply {
            add(Calendar.HOUR_OF_DAY, 1)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val millisUntilNextHour = (nextHour.timeInMillis - now.timeInMillis)
            .coerceAtLeast(HOURLY_CHECK_INTERVAL_MS)
        mainHandler.postDelayed(hourlyAnnouncementRunnable, millisUntilNextHour)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val languageResult = tts?.setLanguage(Locale("vi", "VN"))
            isTtsReady = languageResult != null &&
                    languageResult != TextToSpeech.LANG_MISSING_DATA &&
                    languageResult != TextToSpeech.LANG_NOT_SUPPORTED
            if (isTtsReady) {
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        mainHandler.post {
                            if (utteranceId != currentUtteranceId) return@post
                            speechStarted = true
                            speechTimeout?.let(mainHandler::removeCallbacks)
                            speechTimeout = null
                            voiceState = "Đang đọc ${currentSpeech?.label}"
                            publishDebugStatus()
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        mainHandler.post {
                            if (utteranceId == currentUtteranceId) {
                                finishCurrentSpeech("Đã đọc xong ${currentSpeech?.label}")
                            }
                        }
                    }

                    override fun onError(utteranceId: String?) {
                        mainHandler.post {
                            if (utteranceId == currentUtteranceId) {
                                retryCurrentSpeech("TTS báo lỗi khi đọc")
                            }
                        }
                    }
                })
                voiceState = if (speechQueue.isEmpty()) "Sẵn sàng" else "Sẵn sàng; đang chờ ${speechQueue.size} câu"
                publishDebugStatus()
                drainSpeechQueue()
            } else {
                voiceState = "Không hỗ trợ tiếng Việt trên TTS này"
                publishDebugStatus()
                retryTtsInitializationIfNeeded()
            }
        } else {
            isTtsReady = false
            voiceState = "Khởi tạo TTS thất bại (mã $status)"
            publishDebugStatus()
            retryTtsInitializationIfNeeded()
        }
    }

    private fun retryTtsInitializationIfNeeded() {
        if (ttsInitAttempts >= 2) return
        mainHandler.postDelayed({
            if (!isRunning || !isTtsReady) {
                tts?.shutdown()
                initializeTts()
            }
        }, SPEECH_RETRY_DELAY_MS)
    }

    private fun enqueueSpeech(message: String, label: String) {
        speechQueue.addLast(PendingSpeech(message, label))
        if (isTtsReady) {
            voiceState = "Đang xếp ${speechQueue.size} câu chờ đọc"
        } else {
            voiceState = "Chờ TTS sẵn sàng; ${speechQueue.size} câu đang đợi"
        }
        publishDebugStatus()
        drainSpeechQueue()
    }

    private fun drainSpeechQueue() {
        if (!isTtsReady || currentSpeech != null || speechQueue.isEmpty()) return
        currentSpeech = speechQueue.removeFirst()
        speechStarted = false
        speakCurrentSpeech()
    }

    private fun speakCurrentSpeech() {
        val speech = currentSpeech ?: return
        if (!isTtsReady || tts == null) {
            voiceState = "TTS chưa sẵn sàng; ${speech.label} đang chờ"
            publishDebugStatus()
            return
        }

        val utteranceId = "btc_${++speechSequence}"
        currentUtteranceId = utteranceId
        speechStarted = false
        voiceState = "Đang gửi ${speech.label} tới TTS"
        publishDebugStatus()

        val result = tts?.speak(speech.message, TextToSpeech.QUEUE_ADD, null, utteranceId)
            ?: TextToSpeech.ERROR
        if (result == TextToSpeech.ERROR) {
            retryCurrentSpeech("TTS từ chối phát câu đọc")
            return
        }

        val timeout = Runnable {
            if (currentUtteranceId == utteranceId && !speechStarted) {
                retryCurrentSpeech("TTS không bắt đầu đọc trong 10 giây")
            }
        }
        speechTimeout = timeout
        mainHandler.postDelayed(timeout, SPEECH_START_TIMEOUT_MS)
    }

    private fun retryCurrentSpeech(reason: String) {
        val speech = currentSpeech ?: return
        speechTimeout?.let(mainHandler::removeCallbacks)
        speechTimeout = null
        tts?.stop()
        currentUtteranceId = null
        speechStarted = false

        if (speech.retries < MAX_SPEECH_RETRIES) {
            currentSpeech = speech.copy(retries = speech.retries + 1)
            voiceState = "$reason; thử đọc lại lần cuối"
            publishDebugStatus()
            mainHandler.postDelayed({
                if (isRunning && isTtsReady && currentSpeech != null) speakCurrentSpeech()
            }, SPEECH_RETRY_DELAY_MS)
        } else {
            finishCurrentSpeech("Không đọc được ${speech.label}: $reason")
        }
    }

    private fun finishCurrentSpeech(result: String) {
        speechTimeout?.let(mainHandler::removeCallbacks)
        speechTimeout = null
        currentUtteranceId = null
        currentSpeech = null
        speechStarted = false
        voiceState = result
        publishDebugStatus()
        drainSpeechQueue()
    }

    private fun connectWebSocket() {
        if (!isRunning) return
        socketState = "Đang kết nối"
        publishDebugStatus()

        val request = Request.Builder()
            .url(BINANCE_FUTURES_LAST_PRICE_URL)
            .build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!isRunning) return
                socketState = "Đã kết nối; chờ dữ liệu"
                publishDebugStatus()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val lastPrice = json.getString("c").toDouble()
                    lastWebSocketMessageAt = System.currentTimeMillis()
                    lastMessageTime = currentTimeText()
                    lastMessagePrice = formatPrice(lastPrice)
                    socketState = "Đang nhận dữ liệu"
                    dataSourceState = "WebSocket Binance Futures"
                    lastError = "Không có"
                    retryState = "—"
                    publishDebugStatus()
                    handleNewPrice(lastPrice)
                } catch (e: Exception) {
                    lastError = "Lỗi xử lý WebSocket: ${e.message ?: e.javaClass.simpleName}"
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
        retryState = "Thử lại WebSocket sau 5 giây"
        publishDebugStatus()
        mainHandler.postDelayed({
            if (isRunning) connectWebSocket()
        }, RECONNECT_DELAY_MS)
    }

    private fun pollRestPrice() {
        if (!isRunning || restRequestInFlight) return
        restRequestInFlight = true
        val request = Request.Builder()
            .url(BINANCE_FUTURES_REST_PRICE_URL)
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                mainHandler.post {
                    restRequestInFlight = false
                    if (!isRunning) return@post
                    lastError = "REST Binance Futures: ${e.message ?: e.javaClass.simpleName}"
                    retryState = "REST thử lại sau 1 giây"
                    publishDebugStatus()
                }
            }

            override fun onResponse(call: Call, response: Response) {
                val price = try {
                    response.use {
                        if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
                        val body = it.body?.string() ?: throw IOException("Phản hồi rỗng")
                        val value = JSONObject(body).getString("price").toDouble()
                        if (value <= 0.0 || !value.isFinite()) {
                            throw IOException("Giá trả về không hợp lệ")
                        }
                        value
                    }
                } catch (e: Exception) {
                    mainHandler.post {
                        restRequestInFlight = false
                        if (!isRunning) return@post
                        lastError = "REST Binance Futures: ${e.message ?: e.javaClass.simpleName}"
                        retryState = "REST thử lại sau 1 giây"
                        publishDebugStatus()
                    }
                    return
                }

                mainHandler.post {
                    restRequestInFlight = false
                    if (!isRunning) return@post
                    if (lastWebSocketMessageAt == 0L ||
                        System.currentTimeMillis() - lastWebSocketMessageAt >= WEBSOCKET_STALE_AFTER_MS
                    ) {
                        lastMessageTime = currentTimeText()
                        lastMessagePrice = formatPrice(price)
                        dataSourceState = "REST Binance Futures (dự phòng)"
                        if (lastWebSocketMessageAt == 0L) {
                            if (socketState == "Đã kết nối; chờ dữ liệu") {
                                socketState = "WebSocket mở nhưng không có dữ liệu"
                            }
                            if (lastError == "Không có") {
                                lastError = "WebSocket chưa gửi dữ liệu; đang dùng REST"
                            }
                        } else {
                            socketState = "WebSocket im lặng; REST đang cập nhật"
                        }
                        retryState = "REST cập nhật mỗi 1 giây"
                        publishDebugStatus()
                        handleNewPrice(price)
                    }
                }
            }
        })
    }

    private fun currentTimeText(): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

    private fun formatPrice(price: Double): String = String.format(Locale.US, "$%,.1f", price)

    private fun publishDebugStatus() {
        val snapshot = DebugSnapshot(
            service = serviceState,
            socket = socketState,
            dataSource = dataSourceState,
            lastMessage = lastMessageTime,
            lastPrice = lastMessagePrice,
            lastError = lastError,
            retry = retryState,
            voice = voiceState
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

        alertEngine.processPrice(price).forEach { milestone ->
            enqueueSpeech(
                "Đã chạm mốc ${String.format(Locale.US, "%,d", milestone)} đô la",
                "mốc $milestone"
            )
        }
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
            nm.createNotificationChannel(monitorChannel)
        }
    }

    override fun onDestroy() {
        isRunning = false
        onHourlyAnnouncementsChanged = null
        mainHandler.removeCallbacks(hourlyAnnouncementRunnable)
        webSocket?.close(1000, "Service stopped")
        serviceState = "Đã dừng"
        socketState = "Đã ngắt"
        retryState = "—"
        speechTimeout?.let(mainHandler::removeCallbacks)
        speechQueue.clear()
        currentSpeech = null
        currentUtteranceId = null
        tts?.stop()
        val stoppedSnapshot = DebugSnapshot(
            service = serviceState,
            socket = socketState,
            dataSource = dataSourceState,
            lastMessage = lastMessageTime,
            lastPrice = lastMessagePrice,
            lastError = lastError,
            retry = retryState,
            voice = voiceState
        )
        debugSnapshot = stoppedSnapshot
        onDebugUpdated?.invoke(stoppedSnapshot)
        mainHandler.removeCallbacksAndMessages(null)
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
