package com.infiguard.app.profile

import com.google.crypto.tink.subtle.Ed25519Sign
import com.google.crypto.tink.subtle.Ed25519Verify
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.crypto.ReportCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.security.MessageDigest

data class LocalUserProfile(
    val displayName: String,
    val phoneE164: String,
    val verifiedEmail: String = "",
    val company: String? = null,
    val jobTitle: String? = null,
    val email: String? = null,
    val avatarLocalUri: String? = null,
    val shareNamePublicly: Boolean = true
)

data class SignedCallerName(
    val numberHash: String,
    val displayName: String,
    val verifiedEmail: String,
    val seq: Long,
    val timestampSec: Long,
    val pubKeyHex: String,
    val powNonce: Long,
    val signatureHex: String
)

object ProfileNameSync {
    private const val POW_BITS = 18
    private const val MAX_NAME_LEN = 40

    fun sanitizeName(raw: String): String =
        raw.replace(Regex("[\\p{Cntrl}✓✔☑]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_NAME_LEN)

    fun sanitizeEmail(raw: String): String =
        raw.trim().lowercase().take(64)

    private fun canonicalPrefix(
        numberHash: String, displayName: String, verifiedEmail: String, seq: Long, timestampSec: Long, pubKeyHex: String
    ): ByteArray = "name|$numberHash|$displayName|$verifiedEmail|$seq|$timestampSec|$pubKeyHex|".toByteArray(Charsets.UTF_8)

    suspend fun createNameBroadcast(
        profile: LocalUserProfile,
        seq: Long,
        timestampSec: Long,
        pubKeyHex: String,
        privateKey32Bytes: ByteArray
    ): SignedCallerName? = withContext(Dispatchers.Default) {
        if (!profile.shareNamePublicly) return@withContext null
        val cleanName = sanitizeName(profile.displayName)
        val cleanEmail = sanitizeEmail(profile.verifiedEmail)
        if (cleanName.isEmpty()) return@withContext null
        if (cleanEmail.isNotEmpty() && !cleanEmail.contains("@")) return@withContext null
        val numberHash = NumberHasher.hashE164(profile.phoneE164) ?: return@withContext null
        val prefix = canonicalPrefix(numberHash, cleanName, cleanEmail, seq, timestampSec, pubKeyHex)

        val digest = MessageDigest.getInstance("SHA-256")
        val nonceBuf = ByteBuffer.allocate(8)
        var nonce = 0L

        while (true) {
            if ((nonce and 0xFFFFL) == 0L) ensureActive()
            digest.reset()
            digest.update(prefix)
            nonceBuf.clear()
            nonceBuf.putLong(nonce)
            digest.update(nonceBuf.array())
            if (ReportCrypto.hasLeadingZeroBits(digest.digest(), POW_BITS)) break
            nonce++
        }

        val canonical = prefix + nonceBuf.array()
        val sig = Ed25519Sign(privateKey32Bytes).sign(canonical)
        SignedCallerName(
            numberHash, cleanName, cleanEmail, seq, timestampSec, pubKeyHex, nonce,
            sig.joinToString("") { "%02x".format(it) }
        )
    }

    fun shouldAcceptUpdate(
        incoming: SignedCallerName,
        existingOwnerPubKey: String?,
        existingSeq: Long?,
        nowSec: Long
    ): Boolean {
        if (incoming.timestampSec > nowSec + 300) return false
        if (sanitizeName(incoming.displayName) != incoming.displayName) return false
        if (incoming.verifiedEmail.isNotEmpty() && !incoming.verifiedEmail.contains("@")) return false
        if (existingOwnerPubKey != null) {
            if (incoming.pubKeyHex != existingOwnerPubKey) return false
            if (existingSeq != null && incoming.seq <= existingSeq) return false
        }

        val prefix = canonicalPrefix(
            incoming.numberHash, incoming.displayName, incoming.verifiedEmail, incoming.seq, incoming.timestampSec, incoming.pubKeyHex
        )
        val canonical = prefix + ByteBuffer.allocate(8).putLong(incoming.powNonce).array()
        if (!ReportCrypto.hasLeadingZeroBits(MessageDigest.getInstance("SHA-256").digest(canonical), POW_BITS)) {
            return false
        }
        return try {
            val pub = incoming.pubKeyHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val sig = incoming.signatureHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            Ed25519Verify(pub).verify(sig, canonical)
            true
        } catch (_: Exception) {
            false
        }
    }
}
