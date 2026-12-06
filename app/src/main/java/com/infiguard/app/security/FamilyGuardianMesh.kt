package com.infiguard.app.security

import com.google.crypto.tink.HybridEncrypt
import org.json.JSONObject

object FamilyGuardianMesh {
    fun buildEncryptedScamAlert(
        guardianHybridEncrypt: HybridEncrypt,
        parentLabel: String,
        scamReason: String,
        maskedNumber: String,
        timestampSec: Long
    ): ByteArray {
        val payload = JSONObject().apply {
            put("parent", parentLabel)
            put("reason", scamReason)
            put("number", maskedNumber)
            put("ts", timestampSec)
        }.toString().toByteArray(Charsets.UTF_8)
        return guardianHybridEncrypt.encrypt(payload, "InfiGuard-Guardian-v1".toByteArray(Charsets.UTF_8))
    }
}
