package com.infiguard.app.profile

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class SimSlotOption(
    val subscriptionId: Int,
    val slotIndex: Int,
    val carrierLabel: String,
    val mcc: String,
    val mnc: String,
    val simNumberHint: String?
)

object SimBindingManager {
    @SuppressLint("MissingPermission")
    fun getActiveSims(context: Context): List<SimSlotOption> {
        val subMgr = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        val list: List<SubscriptionInfo> = runCatching { subMgr.activeSubscriptionInfoList }.getOrNull() ?: return emptyList()

        return list.map { info ->
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { subMgr.getPhoneNumber(info.subscriptionId) }.getOrNull()?.takeIf { it.isNotBlank() }
            } else {
                @Suppress("DEPRECATION")
                info.number?.takeIf { it.isNotBlank() }
            }
            val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.mccString.orEmpty() else info.mcc.toString()
            val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.mncString.orEmpty() else info.mnc.toString()

            SimSlotOption(
                subscriptionId = info.subscriptionId,
                slotIndex = info.simSlotIndex,
                carrierLabel = "SIM ${info.simSlotIndex + 1} (${info.carrierName ?: "Carrier"})",
                mcc = mcc,
                mnc = mnc,
                simNumberHint = hint
            )
        }
    }

    fun computeSimFingerprint(sim: SimSlotOption, phoneE164: String, devicePubKeyHex: String): String {
        val data = "${sim.subscriptionId}|${sim.slotIndex}|${sim.mcc}|${sim.mnc}|$phoneE164"
        val mac = Mac.getInstance("HmacSHA256").apply {
            init(SecretKeySpec(devicePubKeyHex.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        }
        return mac.doFinal(data.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun isSimStillBound(
        context: Context,
        boundSubId: Int?,
        boundFingerprint: String?,
        phoneE164: String,
        devicePubKeyHex: String
    ): Boolean {
        if (boundSubId == null || boundFingerprint == null) return false
        val activeSim = getActiveSims(context).firstOrNull { it.subscriptionId == boundSubId } ?: return false
        val currentFp = computeSimFingerprint(activeSim, phoneE164, devicePubKeyHex)
        return MessageDigest.isEqual(boundFingerprint.toByteArray(Charsets.UTF_8), currentFp.toByteArray(Charsets.UTF_8))
    }
}
