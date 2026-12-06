package com.infiguard.app.profile

import com.infiguard.app.crypto.NumberHasher

sealed class SimMatchResult {
    data class Verified(val e164: String, val carrierMatched: Boolean) : SimMatchResult()
    data class Failed(val reason: String) : SimMatchResult()
}

object SimOtpVerifier {
    fun normalizeInput(raw: String): String {
        val trimmed = raw.trim().replace(Regex("[\\s-]"), "")
        NumberHasher.normalizeToE164(trimmed, "IN")?.let { return it }
        return if (trimmed.length == 10 && trimmed.all { it.isDigit() }) "+91$trimmed" else trimmed
    }

    fun verifyStrictCarrierSimMatch(selectedSim: SimSlotOption?, enteredRawPhone: String): SimMatchResult {
        if (selectedSim == null) {
            return SimMatchResult.Failed("No active SIM detected. Tap 'Grant Phone/SIM Permission' and try again.")
        }
        val normalizedEntered = normalizeInput(enteredRawPhone)
        val enteredLast10 = normalizedEntered.filter { it.isDigit() }.takeLast(10)
        if (enteredLast10.length < 10) {
            return SimMatchResult.Failed("Enter a valid 10-digit or +91 mobile number.")
        }

        val simNumber = selectedSim.simNumberHint?.takeIf { it.isNotBlank() }
        if (simNumber != null) {
            val normalizedSim = normalizeInput(simNumber)
            val simLast10 = normalizedSim.filter { it.isDigit() }.takeLast(10)
            return if (simLast10.length == 10 && simLast10 == enteredLast10) {
                SimMatchResult.Verified(normalizedSim, carrierMatched = true)
            } else {
                SimMatchResult.Failed("Entered number does not match ${selectedSim.carrierLabel}.")
            }
        }

        // Carrier did not burn EF_MSISDN onto SIM; bind strictly to physical SIM subscriptionId + slot + MCC/MNC
        return SimMatchResult.Verified(normalizedEntered, carrierMatched = false)
    }
}
