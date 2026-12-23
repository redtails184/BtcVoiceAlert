package com.example.btcvoicealert

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvPrice: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Xin quyền thông báo trên Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101
                )
            }
        }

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

        layout.addView(tvSubtitle)
        layout.addView(tvPrice)
        layout.addView(btnStart)
        layout.addView(btnStop)
        setContentView(layout)

        BtcMonitorService.onPriceUpdated = { priceText ->
            tvPrice.text = priceText
        }
    }

    override fun onDestroy() {
        BtcMonitorService.onPriceUpdated = null
        super.onDestroy()
    }
}
