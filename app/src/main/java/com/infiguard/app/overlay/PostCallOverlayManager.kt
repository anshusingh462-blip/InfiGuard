package com.infiguard.app.overlay

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.*
import android.provider.ContactsContract
import android.provider.Settings
import android.view.*
import android.widget.Button
import android.widget.TextView
import com.infiguard.app.R
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.crypto.ReportCrypto
import com.infiguard.app.data.LocalDb
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.infiguard.app.fast.FastPrefixGate
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.screening.ProtectedServicesRegistry
import com.infiguard.app.security.TraiDndHelper
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.*
import org.json.JSONObject

object PostCallOverlayManager {
    private var postView: View? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun show(context: Context, model: PostCallUiModel) {
        if (!Settings.canDrawOverlays(context)) return
        dismiss(context)

        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = LayoutInflater.from(context).inflate(R.layout.overlay_post_call_card, null)

        view.findViewById<TextView>(R.id.tvPostName).text = model.titleName
        view.findViewById<TextView>(R.id.tvPostSubtitle).text = model.subtitle

        val submitChip: (String) -> Unit = { label ->
            AfterCallNameSuggester.submitSuggestedNameAsync(
                context, model.e164, label, KeyManager.getPubKeyHex(context), KeyManager.getPrivateKey(context)
            )
            dismiss(context)
        }
        view.findViewById<Button>(R.id.chipDelivery).setOnClickListener { submitChip("Delivery Partner") }
        view.findViewById<Button>(R.id.chipCourier).setOnClickListener { submitChip("Courier") }
        view.findViewById<Button>(R.id.chipService).setOnClickListener { submitChip("Service Technician") }
        view.findViewById<Button>(R.id.chipTypeName).setOnClickListener {
            dismiss(context)
            AfterCallNameSuggester.launchCustomNameDialog(context, model.e164, model.titleName.takeIf { it != model.e164 })
        }

        view.findViewById<Button>(R.id.btnPostBlock).setOnClickListener {
            LocalDb.addLocalBlockAsync(model.e164)
            dismiss(context)
        }

        view.findViewById<Button>(R.id.btnPostReportSpam).setOnClickListener {
            if (ProtectedServicesRegistry.isProtectedNumber(model.e164)) { dismiss(context); return@setOnClickListener }
            bgScope.launch {
                if (!LocalDb.isMailAndSimVerified()) return@launch
                val hash = NumberHasher.hashE164(model.e164) ?: return@launch
                val p20 = FastPrefixGate().prefix20(model.e164)
                val report = ReportCrypto.createReport(
                    hash, "spam", System.currentTimeMillis() / 1000L,
                    KeyManager.getPubKeyHex(context), KeyManager.getPrivateKey(context)
                )
                val json = JSONObject().apply {
                    put("type", "spam"); put("hash", report.numberHash); put("p20", p20)
                    put("cat", report.category); put("ts", report.timestampSec)
                    put("pk", report.pubKeyHex); put("nonce", report.powNonce); put("sig", report.signatureHex)
                }.toString()
                LocalDb.insertVerifiedSpamReport(report, p20)
                LocalDb.prefixGate.add(p20)
                CallerSearchEngine.invalidateHotCache(model.e164)
                LocalDb.enqueueOutboxJson(json, report.timestampSec)
                WorkManager.getInstance(context.applicationContext).enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
            }
            dismiss(context)
        }

        view.findViewById<Button>(R.id.btnPostSave).setOnClickListener {
            val saveIntent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                type = ContactsContract.RawContacts.CONTENT_TYPE
                putExtra(ContactsContract.Intents.Insert.PHONE, model.e164)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(saveIntent)
            dismiss(context)
        }

        view.findViewById<Button>(R.id.btnPostDnd1909).setOnClickListener {
            TraiDndHelper.open1909ComplaintDraft(context, model.e164)
            dismiss(context)
        }
        view.findViewById<Button>(R.id.btnPostWhatsApp).setOnClickListener {
            bgScope.launch {
                val res = runCatching { CallerSearchEngine.search(model.e164).firstOrNull() }.getOrNull()
                val risky = res?.statusLabel?.contains("Spam", ignoreCase = true) == true ||
                    res?.statusLabel?.contains("Blocked", ignoreCase = true) == true
                withContext(Dispatchers.Main) {
                    if (risky) {
                        CallerOverlayManager.showScamAlert(
                            context.applicationContext,
                            "WhatsApp Safety Warning",
                            "${model.e164} has spam/scam reports (${res?.statusLabel}). Proceed with caution."
                        )
                    } else {
                        val digits = model.e164.removePrefix("+")
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                    }
                    dismiss(context)
                }
            }
        }

        view.findViewById<Button>(R.id.btnPostClose).setOnClickListener { dismiss(context) }

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 100
        }

        wm.addView(view, params)
        postView = view
        mainHandler.postDelayed({ dismiss(context) }, 12_000L)
    }

    fun dismiss(context: Context) {
        mainHandler.removeCallbacksAndMessages(null)
        val view = postView ?: return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        runCatching { wm.removeViewImmediate(view) }
        postView = null
    }
}
