package com.example.btcvoicealert

import kotlin.math.abs

class PriceAlertEngine(
    private val stepUsd: Double = 100.0,                 // Bước giá tròn trăm ($100)
    private val hysteresisBuffer: Double = 15.0,         // Vùng đệm chống nhiễu biên ($15)
    private val sameLevelCooldownMs: Long = 5 * 60 * 1000L, // 5 phút không đọc lại cùng 1 mốc
    private val globalCooldownMs: Long = 10 * 1000L      // Tối thiểu 10 giây giữa 2 lần đọc
) {
    private var lastAnnouncedLevel: Int? = null
    private var lastAnnouncedTime: Long = 0L
    private val levelHistory = mutableMapOf<Int, Long>()

    fun processPrice(price: Double, nowMs: Long = System.currentTimeMillis()): Int? {
        val currentLevel = (price / stepUsd).toInt()
        val exactMilestone = currentLevel * stepUsd.toInt()

        // Lần đầu tiên nhận giá: ghi nhận mốc hiện tại, không đọc ngay tránh giật mình
        if (lastAnnouncedLevel == null) {
            lastAnnouncedLevel = currentLevel
            return null
        }

        // 1. Chặn spam toàn cục
        if (nowMs - lastAnnouncedTime < globalCooldownMs) return null

        // 2. Bỏ qua nếu vẫn nằm trong cùng mốc $100 cũ
        if (currentLevel == lastAnnouncedLevel) return null

        // 3. Kiểm tra vùng đệm Hysteresis (chống giật quanh mốc tròn trăm)
        val distanceFromMilestone = abs(price - exactMilestone)
        val levelDiff = abs(currentLevel - lastAnnouncedLevel!!)
        if (levelDiff == 1 && distanceFromMilestone < hysteresisBuffer) {
            return null
        }

        // 4. Kiểm tra lịch sử mốc này có vừa được đọc chưa
        val lastTimeThisLevel = levelHistory[currentLevel] ?: 0L
        if (nowMs - lastTimeThisLevel < sameLevelCooldownMs) {
            return null
        }

        // Đạt toàn bộ điều kiện -> Lưu trạng thái và trả về mốc cần đọc
        lastAnnouncedLevel = currentLevel
        lastAnnouncedTime = nowMs
        levelHistory[currentLevel] = nowMs

        return exactMilestone
    }
}
