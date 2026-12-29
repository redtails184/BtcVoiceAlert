package com.example.btcvoicealert

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvPrice: TextView
    private lateinit var debugValues: List<TextView>
    private lateinit var btnHourlyAnnouncement: Button
    private var hourlyAnnouncementsEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101
                )
            }
        }

        hourlyAnnouncementsEnabled = getSharedPreferences(
            BtcMonitorService.PREFERENCES_NAME, MODE_PRIVATE
        ).getBoolean(BtcMonitorService.PREFERENCE_HOURLY_ANNOUNCEMENTS, false)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 128, 64, 64)
        }

        val tvSubtitle = TextView(this).apply {
            text = "Binance Futures USD-M (Last Price)"
            textSize = 14f
        }

        tvPrice = TextView(this).apply {
            text = BtcMonitorService.currentPriceText
            textSize = 36f
            setPadding(0, 16, 0, 48)
        }

        val btnStart = Button(this).apply {
            text = "Bắt đầu theo dõi & đọc giá"
            setOnClickListener {
                val intent = Intent(this@MainActivity, BtcMonitorService::class.java)
                ContextCompat.startForegroundService(this@MainActivity, intent)
            }
        }

        val btnStop = Button(this).apply {
            text = "Dừng theo dõi"
            setOnClickListener {
                stopService(Intent(this@MainActivity, BtcMonitorService::class.java))
                tvPrice.text = "Đã dừng"
            }
        }

        btnHourlyAnnouncement = Button(this).apply {
            updateHourlyAnnouncementButton()
            setOnClickListener {
                hourlyAnnouncementsEnabled = !hourlyAnnouncementsEnabled
                getSharedPreferences(BtcMonitorService.PREFERENCES_NAME, MODE_PRIVATE)
                    .edit()
                    .putBoolean(BtcMonitorService.PREFERENCE_HOURLY_ANNOUNCEMENTS, hourlyAnnouncementsEnabled)
                    .apply()
                updateHourlyAnnouncementButton()
                BtcMonitorService.onHourlyAnnouncementsChanged?.invoke(hourlyAnnouncementsEnabled)
            }
        }

        layout.addView(tvSubtitle)
        layout.addView(tvPrice)
        layout.addView(btnStart)
        layout.addView(btnStop)
        layout.addView(btnHourlyAnnouncement)
        layout.addView(createDebugPanel())
        setContentView(layout)

        BtcMonitorService.onPriceUpdated = { priceText ->
            tvPrice.text = priceText
        }
        BtcMonitorService.onDebugUpdated = ::renderDebugStatus
        BtcMonitorService.onHourlyAnnouncementsChanged = { enabled ->
            hourlyAnnouncementsEnabled = enabled
            updateHourlyAnnouncementButton()
        }
        renderDebugStatus(BtcMonitorService.debugSnapshot)
    }

    private fun updateHourlyAnnouncementButton() {
        btnHourlyAnnouncement.text = if (hourlyAnnouncementsEnabled) {
            "Tắt thông báo giờ tròn"
        } else {
            "Bật thông báo giờ tròn"
        }
    }

    private fun createDebugPanel(): LinearLayout {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 16, 20, 16)
            background = GradientDrawable().apply {
                setColor(Color.rgb(35, 35, 35))
                cornerRadius = 12f
                setStroke(1, Color.rgb(90, 90, 90))
            }
        }

        val heading = TextView(this).apply {
            text = "Chẩn đoán kết nối"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 8)
        }
        panel.addView(heading)

        val fields = listOf(
            "Dịch vụ",
            "WebSocket",
            "Nguồn giá",
            "Tin nhắn cuối",
            "Giá cuối nhận",
            "Lỗi gần nhất",
            "Kết nối lại",
            "Giọng đọc"
        )
        val table = TableLayout(this).apply {
            isStretchAllColumns = true
        }
        debugValues = fields.map { label ->
            val row = TableRow(this)
            val labelView = TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(Color.LTGRAY)
                setPadding(0, 6, 12, 6)
            }
            val valueView = TextView(this).apply {
                text = "—"
                textSize = 13f
                setTextColor(Color.WHITE)
                setPadding(0, 6, 0, 6)
            }
            row.addView(labelView, TableRow.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(valueView, TableRow.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
            table.addView(
                row,
                TableLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
            valueView
        }
        panel.addView(table)
        return panel
    }

    private fun renderDebugStatus(status: BtcMonitorService.DebugSnapshot) {
        if (!::debugValues.isInitialized) return
        val values = listOf(
            status.service,
            status.socket,
            status.dataSource,
            status.lastMessage,
            status.lastPrice,
            status.lastError,
            status.retry,
            status.voice
        )
        debugValues.zip(values).forEach { (view, value) -> view.text = value }
    }

    override fun onDestroy() {
        BtcMonitorService.onPriceUpdated = null
        BtcMonitorService.onDebugUpdated = null
        BtcMonitorService.onHourlyAnnouncementsChanged = null
        super.onDestroy()
    }
}
