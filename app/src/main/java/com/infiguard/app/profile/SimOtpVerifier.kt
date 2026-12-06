package com.infiguard.app.profile

import com.infiguard.app.crypto.NumberHasher

object SimOtpVerifier {
    fun normalizeInput(raw: String): String {
        val trimmed = raw.trim().replace(Regex("[\\s-]"), "")
        NumberHasher.normalizeToE164(trimmed, "IN")?.let { return it }
        return if (trimmed.length == 10 && trimmed.all { it.isDigit() }) "+91$trimmed" else trimmed
    }

    /**
     * Verifies that the entered number strictly matches the carrier-reported phone number
     * on the active physical SIM slot (Android SubscriptionManager).
     * Never exposes an OTP in-app where it could be copied or spoofed.
     */
    fun verifyStrictCarrierSimMatch(selectedSim: SimSlotOption?, enteredRawPhone: String): String? {
        val simNumber = selectedSim?.simNumberHint?.takeIf { it.isNotBlank() } ?: return null
        val normalizedSim = normalizeInput(simNumber)
        val normalizedEntered = normalizeInput(enteredRawPhone)

        val simLast10 = normalizedSim.filter { it.isDigit() }.takeLast(10)
        val enteredLast10 = normalizedEntered.filter { it.isDigit() }.takeLast(10)
        return if (simLast10.length == 10 && simLast10 == enteredLast10) normalizedSim else null
    }
}
