package com.infiguard.app.security

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import com.google.crypto.tink.CleartextKeysetHandle
import com.google.crypto.tink.HybridDecrypt
import com.google.crypto.tink.HybridEncrypt
import com.google.crypto.tink.JsonKeysetReader
import com.google.crypto.tink.JsonKeysetWriter
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.hybrid.HybridConfig
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.data.LocalDb
import com.infiguard.app.sync.NostrEventSigner
import com.infiguard.app.sync.NostrRelayPool
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLDecoder
import java.net.URLEncoder

data class PairedGuardian(val id: String, val name: String, val pubKeysetB64: String)
data class DecryptedGuardianAlert(val parentName: String, val reason: String, val maskedNumber: String, val timestampSec: Long)

object FamilyGuardianMesh {
    private const val PREFS = "infiguard_guardian_prefs"
    private const val KEY_OWN_PRIV_KEYSET = "own_hybrid_priv_json"
    private const val KEY_PAIRED_ID = "paired_guardian_id"
    private const val KEY_PAIRED_NAME = "paired_guardian_name"
    private const val KEY_PAIRED_PUB_B64 = "paired_guardian_pub_b64"
    private val CONTEXT_INFO = "InfiGuard-Guardian-v1".toByteArray(Charsets.UTF_8)

    @Volatile private var hybridReady = false

    private fun ensureTink() {
        if (!hybridReady) {
            synchronized(this) {
                if (!hybridReady) {
                    HybridConfig.register()
                    hybridReady = true
                }
            }
        }
    }

    @Synchronized
    private fun getOrCreateOwnKeyset(context: Context): KeysetHandle {
        ensureTink()
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedJson = prefs.getString(KEY_OWN_PRIV_KEYSET, null)
        if (!savedJson.isNullOrBlank()) {
            val loaded = runCatching {
                CleartextKeysetHandle.read(JsonKeysetReader.withString(savedJson))
            }.getOrNull()
            if (loaded != null) return loaded
        }
        val fresh = KeysetHandle.generateNew(KeyTemplates.get("ECIES_P256_HKDF_HMAC_SHA256_AES128_GCM"))
        val baos = ByteArrayOutputStream()
        CleartextKeysetHandle.write(fresh, JsonKeysetWriter.withOutputStream(baos))
        prefs.edit().putString(KEY_OWN_PRIV_KEYSET, baos.toString(Charsets.UTF_8.name())).commit()
        return fresh
    }

    fun getOwnGuardianId(context: Context): String =
        KeyManager.getPubKeyHex(context).take(16).uppercase()

    fun buildOwnQrPayload(context: Context, displayName: String): String {
        val handle = getOrCreateOwnKeyset(context)
        val pubHandle = handle.publicKeysetHandle
        val baos = ByteArrayOutputStream()
        CleartextKeysetHandle.write(pubHandle, JsonKeysetWriter.withOutputStream(baos))
        val pubB64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
        val id = getOwnGuardianId(context)
        val encodedName = URLEncoder.encode(displayName.ifBlank { "Family Member" }, "UTF-8")
        return "infiguard://guardian?id=$id&name=$encodedName&pub=$pubB64"
    }

    fun generateQrBitmap(payload: String, sizePx: Int = 600): Bitmap {
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx)
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
        for (x in 0 until sizePx) {
            for (y in 0 until sizePx) {
                bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }

    suspend fun scanQrFromBitmap(bitmap: Bitmap): String? = runCatching {
        val image = InputImage.fromBitmap(bitmap, 0)
        val barcodes = BarcodeScanning.getClient().process(image).await()
        barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
    }.getOrNull()

    suspend fun scanQrFromUri(context: Context, uri: Uri): String? = runCatching {
        val image = InputImage.fromFilePath(context, uri)
        val barcodes = BarcodeScanning.getClient().process(image).await()
        barcodes.firstOrNull { !it.rawValue.isNullOrBlank() }?.rawValue
    }.getOrNull()

    fun pairGuardianFromQr(context: Context, rawQr: String): PairedGuardian? {
        val uri = runCatching { Uri.parse(rawQr.trim()) }.getOrNull() ?: return null
        if (uri.scheme != "infiguard" || uri.host != "guardian") return null
        val id = uri.getQueryParameter("id")?.takeIf { it.isNotBlank() } ?: return null
        val rawName = uri.getQueryParameter("name") ?: "Family Guardian"
        val name = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
        val pubB64 = uri.getQueryParameter("pub")?.takeIf { it.isNotBlank() } ?: return null

        // Validate public keyset before saving
        ensureTink()
        val pubBytes = Base64.decode(pubB64, Base64.NO_WRAP or Base64.URL_SAFE)
        val pubHandle = runCatching {
            CleartextKeysetHandle.read(JsonKeysetReader.withBytes(pubBytes))
        }.getOrNull() ?: return null
        pubHandle.getPrimitive(HybridEncrypt::class.java)

        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PAIRED_ID, id)
            .putString(KEY_PAIRED_NAME, name)
            .putString(KEY_PAIRED_PUB_B64, pubB64)
            .commit()

        return PairedGuardian(id, name, pubB64)
    }

    fun getPairedGuardian(context: Context): PairedGuardian? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = prefs.getString(KEY_PAIRED_ID, null) ?: return null
        val name = prefs.getString(KEY_PAIRED_NAME, "Family Guardian") ?: "Family Guardian"
        val pub = prefs.getString(KEY_PAIRED_PUB_B64, null) ?: return null
        return PairedGuardian(id, name, pub)
    }

    fun unpairGuardian(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_PAIRED_ID)
            .remove(KEY_PAIRED_NAME)
            .remove(KEY_PAIRED_PUB_B64)
            .commit()
    }

    fun wipeAll(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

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
        return guardianHybridEncrypt.encrypt(payload, CONTEXT_INFO)
    }

    suspend fun sendEncryptedAlertAsync(context: Context, scamReason: String, e164: String) {
        val guardian = getPairedGuardian(context) ?: return
        runCatching {
            ensureTink()
            val pubBytes = Base64.decode(guardian.pubKeysetB64, Base64.NO_WRAP or Base64.URL_SAFE)
            val pubHandle = CleartextKeysetHandle.read(JsonKeysetReader.withBytes(pubBytes))
            val enc = pubHandle.getPrimitive(HybridEncrypt::class.java)

            val parentLabel = LocalDb.getProfile()?.displayName ?: "Family Member"
            val masked = if (e164.length >= 6) e164.take(3) + "*****" + e164.takeLast(4) else "Unknown"
            val nowSec = System.currentTimeMillis() / 1000L
            val cipherBytes = buildEncryptedScamAlert(enc, parentLabel, scamReason, masked, nowSec)

            val outerPayload = JSONObject().apply {
                put("type", "guardian_alert")
                put("to", guardian.id)
                put("ct", Base64.encodeToString(cipherBytes, Base64.NO_WRAP))
                put("ts", nowSec)
            }.toString()

            val signed = NostrEventSigner.wrapPayloadToNostrEvent(
                context = context.applicationContext,
                payloadJson = outerPayload,
                createdAtSec = nowSec,
                tTag = "infiguard-guardian",
                dTagOverride = guardian.id
            )
            NostrRelayPool.broadcastEvent(signed)
        }
    }

    fun decryptAlert(context: Context, cipherB64: String): DecryptedGuardianAlert? = runCatching {
        ensureTink()
        val handle = getOrCreateOwnKeyset(context)
        val dec = handle.getPrimitive(HybridDecrypt::class.java)
        val plain = dec.decrypt(Base64.decode(cipherB64, Base64.NO_WRAP), CONTEXT_INFO)
        val obj = JSONObject(String(plain, Charsets.UTF_8))
        DecryptedGuardianAlert(
            parentName = obj.optString("parent", "Family Member"),
            reason = obj.optString("reason", "High-risk scam call blocked"),
            maskedNumber = obj.optString("number", "Unknown"),
            timestampSec = obj.optLong("ts", System.currentTimeMillis() / 1000L)
        )
    }.getOrNull()
}
