package com.infiguard.app.overlay

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infiguard.app.ads.PolicySafeAdsManager
import com.infiguard.app.ads.PopupNativeAd
import com.infiguard.app.data.LocalDb
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.screening.CallerSearchResult
import com.infiguard.app.security.DigitalArrestGuard
import com.infiguard.app.security.TraiDndHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CallDetailPopupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val e164 = intent.getStringExtra("extra_e164") ?: ""
        val initialName = intent.getStringExtra("extra_name") ?: "Unknown Caller"
        val initialSubtitle = intent.getStringExtra("extra_subtitle") ?: ""

        setContent {
            val scope = rememberCoroutineScope()
            var info by remember { mutableStateOf(CallerSearchResult(e164, initialName, initialSubtitle)) }
            var noteInput by remember { mutableStateOf("") }
            var isVip by remember { mutableStateOf(false) }
            var safetyWarning by remember { mutableStateOf<String?>(null) }
            var chkOtp by remember { mutableStateOf(false) }
            var chkArrest by remember { mutableStateOf(false) }
            var chkRemote by remember { mutableStateOf(false) }
            val boostActive = remember { PolicySafeAdsManager.isBoostActive(applicationContext) }
            val seniorMode = remember {
                applicationContext.getSharedPreferences("infiguard_prefs", MODE_PRIVATE).getBoolean("senior_mode", false)
            }

            LaunchedEffect(e164) {
                if (e164.isNotBlank() && e164 != "Incoming Call") {
                    withContext(Dispatchers.IO) {
                        LocalDb.init(applicationContext)
                        CallerSearchEngine.search(e164).firstOrNull()?.let { info = it }
                        noteInput = LocalDb.getCallNote(e164) ?: ""
                        isVip = LocalDb.isWhitelisted(e164)
                        safetyWarning = DigitalArrestGuard.buildSafetyWarningIfApplicable(
                            applicationContext,
                            e164,
                            info.matchedName.contains("Unknown", ignoreCase = true) || info.statusLabel.contains("Spam", ignoreCase = true)
                        )
                    }
                }
            }

            MaterialTheme(colorScheme = darkColorScheme(surface = Color(0xFF131D31), onSurface = Color(0xFFF1F5F9))) {
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("Caller Details & Safety") },
                    text = {
                        Column(
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(info.matchedName, style = if (seniorMode) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (info.query.isNotBlank()) Text("Number: ${info.query}", style = MaterialTheme.typography.bodyMedium)
                            if (info.statusLabel.isNotBlank()) Text("Status: ${info.statusLabel}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF38BDF8))
                            if (info.details.isNotBlank()) Text(info.details, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))

                            if (safetyWarning != null) {
                                Text(safetyWarning!!, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFBBF24))
                            }

                            if (e164.isNotBlank() && e164 != "Incoming Call") {
                                OutlinedTextField(
                                    value = noteInput,
                                    onValueChange = { noteInput = it.take(120) },
                                    label = { Text("Private Encrypted Note") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch(Dispatchers.IO) { LocalDb.saveCallNote(e164, noteInput); CallerSearchEngine.search(e164, bypassHotCache = true).firstOrNull()?.let { info = it } }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Save Note") }
                                    OutlinedButton(
                                        onClick = {
                                            val next = !isVip
                                            isVip = next
                                            scope.launch(Dispatchers.IO) { LocalDb.setWhitelisted(e164, next); CallerSearchEngine.search(e164, bypassHotCache = true).firstOrNull()?.let { info = it } }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text(if (isVip) "✓ VIP Allow" else "VIP Allow") }
                                }
                                Text("Is This a Scam? (Quick Check)", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(checked = chkOtp, onCheckedChange = { chkOtp = it })
                                    Text("Asking for OTP / UPI PIN?", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(checked = chkArrest, onCheckedChange = { chkArrest = it })
                                    Text("Claiming Digital Arrest / Police / Customs?", style = MaterialTheme.typography.bodySmall)
                                }
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Checkbox(checked = chkRemote, onCheckedChange = { chkRemote = it })
                                    Text("Asking to install AnyDesk / Share Screen?", style = MaterialTheme.typography.bodySmall)
                                }
                                if (chkOtp || chkArrest || chkRemote) {
                                    Text(
                                        "HIGH SCAM ALERT: Hang up immediately! Never share OTP, UPI PIN, or screen. Dial 1930 if money was lost.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFEF4444),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { TraiDndHelper.open1909ComplaintDraft(this@CallDetailPopupActivity, e164) }) {
                                        Text("1909 DND")
                                    }
                                    TextButton(onClick = {
                                        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:1930")))
                                    }) {
                                        Text("Dial 1930", color = Color(0xFFEF4444))
                                    }
                                }
                                if (false) TextButton(onClick = { }) {
                                    Text("Draft TRAI 1909 DND Complaint")
                                }
                            }
                            if (!boostActive) {
                                Spacer(Modifier.height(4.dp))
                                PopupNativeAd()
                            }
                        }
                    },
                    confirmButton = {
                        Button(onClick = { finish() }) { Text("Close") }
                    }
                )
            }
        }
    }
}
