package com.infiguard.app.sync

import android.content.Context
import com.infiguard.app.crypto.KeyManager
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

object NostrEventSigner {
    private val P = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEFFFFFC2F", 16)
    private val N = BigInteger("FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFEBAAEDCE6AF48A03BBFD25E8CD0364141", 16)
    private val Gx = BigInteger("79BE667EF9DCBBAC55A06295CE870B07029BFCDB2DCE28D959F2815B16F81798", 16)
    private val Gy = BigInteger("483ADA7726A3C4655DA4FBFC0E1108A8FD17B448A68554199C47D08FFB10D4B8", 16)
    private val THREE = BigInteger.valueOf(3)
    private val TWO = BigInteger.valueOf(2)

    private data class Point(val x: BigInteger, val y: BigInteger)

    private fun pointAdd(p1: Point?, p2: Point?): Point? {
        if (p1 == null) return p2
        if (p2 == null) return p1
        if (p1.x == p2.x) {
            if (p1.y != p2.y || p1.y == BigInteger.ZERO) return null
            val lam = THREE.multiply(p1.x.pow(2)).multiply(TWO.multiply(p1.y).modInverse(P)).mod(P)
            val x3 = lam.pow(2).subtract(TWO.multiply(p1.x)).mod(P)
            val y3 = lam.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
            return Point(x3, y3)
        }
        val lam = p2.y.subtract(p1.y).multiply(p2.x.subtract(p1.x).modInverse(P)).mod(P)
        val x3 = lam.pow(2).subtract(p1.x).subtract(p2.x).mod(P)
        val y3 = lam.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
        return Point(x3, y3)
    }

    private fun pointMul(k: BigInteger, p: Point = Point(Gx, Gy)): Point {
        var r: Point? = null
        var add: Point? = p
        var scalar = k.mod(N)
        while (scalar > BigInteger.ZERO) {
            if (scalar.testBit(0)) r = pointAdd(r, add)
            add = pointAdd(add, add)
            scalar = scalar.shiftRight(1)
        }
        return requireNotNull(r) { "Point at infinity" }
    }

    private fun to32Bytes(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
            else -> ByteArray(32 - raw.size) + raw
        }
    }

    private fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    private fun taggedHash(tag: String, vararg msgs: ByteArray): ByteArray {
        val tagHash = sha256(tag.toByteArray(Charsets.UTF_8))
        val md = MessageDigest.getInstance("SHA-256")
        md.update(tagHash)
        md.update(tagHash)
        msgs.forEach { md.update(it) }
        return md.digest()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun deriveSecp256k1PrivKey(context: Context): BigInteger {
        val seed = KeyManager.getPrivateKey(context)
        val h = sha256("InfiGuard-Nostr-secp256k1".toByteArray(Charsets.UTF_8), seed)
        val d = BigInteger(1, h).mod(N.subtract(BigInteger.ONE)).add(BigInteger.ONE)
        return d
    }

    private fun schnorrSign(msg32: ByteArray, privScalar: BigInteger): Pair<String, String> {
        val pubPoint = pointMul(privScalar)
        val d = if (pubPoint.y.testBit(0)) N.subtract(privScalar) else privScalar
        val pxBytes = to32Bytes(pubPoint.x)
        val aux = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val dBytes = to32Bytes(d)
        val t = ByteArray(32)
        val auxHash = taggedHash("BIP0340/aux", aux)
        for (i in 0 until 32) t[i] = (dBytes[i].toInt() xor auxHash[i].toInt()).toByte()

        val rand = taggedHash("BIP0340/nonce", t, pxBytes, msg32)
        val k0 = BigInteger(1, rand).mod(N)
        require(k0 != BigInteger.ZERO) { "Invalid nonce" }
        val rPoint = pointMul(k0)
        val k = if (rPoint.y.testBit(0)) N.subtract(k0) else k0
        val rxBytes = to32Bytes(rPoint.x)
        val e = BigInteger(1, taggedHash("BIP0340/challenge", rxBytes, pxBytes, msg32)).mod(N)
        val s = k.add(e.multiply(d)).mod(N)
        val sigBytes = rxBytes + to32Bytes(s)
        return pxBytes.toHex() to sigBytes.toHex()
    }

    fun wrapPayloadToNostrEvent(context: Context, payloadJson: String, createdAtSec: Long, tTag: String = "infiguard-v1", dTagOverride: String? = null): String {
        val existing = runCatching { JSONObject(payloadJson) }.getOrNull()
        if (existing != null && existing.has("sig") && existing.has("pubkey") && existing.has("kind")) {
            return payloadJson
        }
        val d = deriveSecp256k1PrivKey(context)
        val pubPoint = pointMul(d)
        val pubHex = to32Bytes(pubPoint.x).toHex()

        val tags = JSONArray().apply {
            put(JSONArray(listOf("t", tTag)))
            val hashTag = dTagOverride?.takeIf { it.isNotEmpty() }
                ?: existing?.optString("hash", "")?.takeIf { it.isNotEmpty() }
            if (hashTag != null) put(JSONArray(listOf("d", hashTag)))
        }

        // NIP-01 canonical serialization: [0, pubkey, created_at, kind, tags, content]
        val serialized = JSONArray().apply {
            put(0)
            put(pubHex)
            put(createdAtSec)
            put(30078)
            put(tags)
            put(payloadJson)
        }.toString().replace("\\/", "/")

        val idBytes = sha256(serialized.toByteArray(Charsets.UTF_8))
        val idHex = idBytes.toHex()
        val (_, sigHex) = schnorrSign(idBytes, d)

        return JSONObject().apply {
            put("id", idHex)
            put("pubkey", pubHex)
            put("created_at", createdAtSec)
            put("kind", 30078)
            put("tags", tags)
            put("content", payloadJson)
            put("sig", sigHex)
        }.toString().replace("\\/", "/")
    }
}
