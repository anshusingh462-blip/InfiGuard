package com.infiguard.app.profile

import java.security.MessageDigest

/**
 * Hidden Genesis / Founder Bootstrap Access.
 * Stores ONLY the SHA-256 hash of your secret founder passphrase (never the passphrase itself).
 * Triggered by tapping the "Local Profile & SIM Binding" title 7 times.
 */
object FounderBootstrap {
    // Replace with SHA-256 hex of your own private passphrase before Play Store release
    private const val FOUNDER_PASSPHRASE_SHA256 = "f1bb2a482a081f735d184f0ffef77fd877a7ce6c8d34ca3e50ae099440518a43"

    fun verifyFounderPassphrase(input: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.trim().toByteArray(Charsets.UTF_8))
        val inputHex = digest.joinToString("") { "%02x".format(it) }
        return MessageDigest.isEqual(
            inputHex.toByteArray(Charsets.UTF_8),
            FOUNDER_PASSPHRASE_SHA256.toByteArray(Charsets.UTF_8)
        )
    }
}
