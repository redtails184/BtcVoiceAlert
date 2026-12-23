package com.example.btcvoicealert

class PriceAlertEngine(
    private val stepUsd: Int = 100
) {
    private var currentBandLower: Int? = null
    private var previousPrice: Double? = null
    private var lastAnnouncedMilestone: Int? = null

    init {
        require(stepUsd > 0) { "stepUsd must be positive" }
    }

    fun processPrice(price: Double): List<Int> {
        if (!price.isFinite() || price <= 0.0) return emptyList()

        val previous = previousPrice
        var bandLower = currentBandLower
        if (previous == null || bandLower == null) {
            currentBandLower = (price / stepUsd).toInt() * stepUsd
            previousPrice = price
            return emptyList()
        }

        val alerts = mutableListOf<Int>()
        when {
            price < previous -> {
                while (price <= bandLower.toDouble()) {
                    val milestone = bandLower
                    bandLower -= stepUsd
                    if (milestone != lastAnnouncedMilestone) {
                        alerts.add(milestone)
                        lastAnnouncedMilestone = milestone
                    }
                }
            }

            price > previous -> {
                while (price >= bandLower + stepUsd) {
                    bandLower += stepUsd
                }
            }
        }

        currentBandLower = bandLower
        previousPrice = price
        return alerts
    }
}
