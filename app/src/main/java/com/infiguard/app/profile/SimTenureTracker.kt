package com.infiguard.app.profile

object SimTenureTracker {
    // Starts at 0.2 on Day 0, reaches 1.0 after 14 days of continuous SIM binding
    fun computeTrustWeight(verifiedAtSec: Long?, nowSec: Long): Double {
        if (verifiedAtSec == null || verifiedAtSec <= 0L) return 0.2
        val days = ((nowSec - verifiedAtSec).coerceAtLeast(0L)) / 86_400.0
        return (0.2 + (days / 14.0) * 0.8).coerceIn(0.2, 1.0)
    }
}
