package com.infiguard.app.security

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TraiDndHelper {
    /**
     * Policy-safe TRAI 1909 DND SMS draft via ACTION_SENDTO (zero SEND_SMS permission required).
     */
    fun open1909ComplaintDraft(context: Context, e164: String, description: String = "Unsolicited spam/scam call") {
        val dateStr = SimpleDateFormat("dd/MM/yy", Locale.ENGLISH).format(Date())
        val body = "$description, $e164, $dateStr"
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:1909")).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }
}
