package com.infiguard.app.fast

import java.security.MessageDigest

class FastPrefixGate {
    private val bitset = ByteArray(1 shl 17)

    fun prefix20(e164: String): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(e164.toByteArray(Charsets.UTF_8))
        return ((digest[0].toInt() and 0xFF) shl 12) or
               ((digest[1].toInt() and 0xFF) shl 4) or
               ((digest[2].toInt() and 0xF0) ushr 4)
    }

    fun add(prefix20: Int) {
        val idx = prefix20 and ((1 shl 20) - 1)
        val byteIdx = idx ushr 3
        bitset[byteIdx] = (bitset[byteIdx].toInt() or (1 shl (idx and 7))).toByte()
    }

    fun mightExist(e164: String): Boolean {
        val p = prefix20(e164)
        return (bitset[p ushr 3].toInt() and (1 shl (p and 7))) != 0
    }
}
