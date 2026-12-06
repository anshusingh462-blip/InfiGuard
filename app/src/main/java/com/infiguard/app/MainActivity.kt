package com.infiguard.app

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.infiguard.app.ads.PolicySafeAdsManager
import com.infiguard.app.ads.TestBannerAd
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.LocalDb
import com.infiguard.app.data.LocalProfileEntity
import com.infiguard.app.fast.FastPrefixGate
import com.infiguard.app.profile.*
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.screening.CallerSearchResult
import com.infiguard.app.security.ScreenshotQrScamScanner
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val roleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    private var onScanImagePicked: ((Uri) -> Unit)? = null
    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onScanImagePicked?.invoke(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        PolicySafeAdsManager.preloadInterstitial(applicationContext)
        PolicySafeAdsManager.preloadRewarded(applicationContext)

        val hasTelephony = packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

        setContent {
            MaterialTheme {
                var showContactsDisclosure by remember { mutableStateOf(false) }
                var scanResultText by remember { mutableStateOf<String?>(null) }
                var pendingChallenge by remember { mutableStateOf<SimOtpVerifier.PendingOtpChallenge?>(null) }
                var statusBanner by remember { mutableStateOf<String?>(null) }
                val scope = rememberCoroutineScope()

                onScanImagePicked = { uri ->
                    scope.launch {
                        val res = ScreenshotQrScamScanner.scanImage(applicationContext, uri)
                        scanResultText = "Risk: ${res.riskLevel}\n" +
                            (if (res.findings.isEmpty()) "No obvious scam indicators." else res.findings.joinToString("\n• ", "• "))
                    }
                }

                if (showContactsDisclosure) {
                    AlertDialog(
                        onDismissRequest = { showContactsDisclosure = false },
                        title = { Text("Contacts & Privacy Disclosure") },
                        text = {
                            Text(
                                "InfiGuard reads Contacts locally in RAM so saved contacts are never blocked. " +
                                "Your raw phonebook is never uploaded. Opting in to Community Sync shares only salted Argon2id hashes and sanitized names."
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                showContactsDisclosure = false
                                permLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_PHONE_STATE))
                            }) { Text("Allow") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showContactsDisclosure = false }) { Text("Deny") }
                        }
                    )
                }

                if (scanResultText != null) {
                    AlertDialog(
                        onDismissRequest = { scanResultText = null },
                        title = { Text("Offline Scam Scan Result") },
                        text = { Text(scanResultText!!) },
                        confirmButton = { Button(onClick = { scanResultText = null; PolicySafeAdsManager.showInterstitialIfReady(this@MainActivity) }) { Text("OK") } }
                    )
                }

                Scaffold(bottomBar = { TestBannerAd() }) { innerPadding ->
                    BoxWithConstraints(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                        val isExpanded = maxWidth >= 600.dp
                        InfiGuardAdaptiveScreen(
                            isExpanded = isExpanded,
                            hasTelephony = hasTelephony,
                            sims = if (hasTelephony) SimBindingManager.getActiveSims(this@MainActivity) else emptyList(),
                            pendingOtp = pendingChallenge,
                            statusBanner = statusBanner,
                            onRequestCallScreening = { requestRole(RoleManager.ROLE_CALL_SCREENING) },
                            onRequestUssdGuard = { requestRole(RoleManager.ROLE_CALL_REDIRECTION) },
                            onRequestOverlay = {
                                if (!Settings.canDrawOverlays(this@MainActivity)) {
                                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                                }
                            },
                            onRequestContacts = { showContactsDisclosure = true },
                            onScanScreenshot = { imagePicker.launch("image/*") },
                            onStartSimOtp = { e164 ->
                                val norm = NumberHasher.normalizeToE164(e164) ?: e164
                                val ch = SimOtpVerifier.createChallenge(
                                    norm, KeyManager.getPubKeyHex(this@MainActivity), System.currentTimeMillis() / 1000L
                                )
                                pendingChallenge = ch
                                SimOtpVerifier.launchLoopbackSmsIntent(this@MainActivity, ch)
                                statusBanner = "Send the loopback SMS, then enter the 6-digit code below."
                            },
                            onConfirmSimOtp = { code, name, company, shareName, sim ->
                                val ch = pendingChallenge ?: return@InfiGuardAdaptiveScreen
                                val nowSec = System.currentTimeMillis() / 1000L
                                if (!SimOtpVerifier.verifyCode(code, ch, nowSec)) {
                                    statusBanner = "Invalid or expired OTP."
                                    return@InfiGuardAdaptiveScreen
                                }
                                scope.launch {
                                    val pubHex = KeyManager.getPubKeyHex(applicationContext)
                                    val priv = KeyManager.getPrivateKey(applicationContext)
                                    val fp = sim?.let { SimBindingManager.computeSimFingerprint(it, ch.phoneE164, pubHex) }
                                    LocalDb.saveProfile(
                                        LocalProfileEntity(
                                            displayName = name, phoneE164 = ch.phoneE164, company = company.ifBlank { null },
                                            jobTitle = null, email = null, avatarLocalUri = null,
                                            boundSubId = sim?.subscriptionId, boundSlotIndex = sim?.slotIndex,
                                            simFingerprint = fp, isPhoneVerified = true, verifiedAt = nowSec,
                                            shareNamePublicly = shareName, updatedAt = nowSec
                                        )
                                    )
                                    if (shareName) {
                                        val claim = ProfileNameSync.createNameBroadcast(
                                            LocalUserProfile(name, ch.phoneE164, company, shareNamePublicly = true),
                                            seq = nowSec, timestampSec = nowSec, pubKeyHex = pubHex, privateKey32Bytes = priv
                                        )
                                        if (claim != null) {
                                            val p20 = FastPrefixGate().prefix20(ch.phoneE164)
                                            val json = JSONObject().apply {
                                                put("type", "name"); put("hash", claim.numberHash); put("p20", p20)
                                                put("name", claim.displayName); put("seq", claim.seq)
                                                put("ts", claim.timestampSec); put("pk", claim.pubKeyHex)
                                                put("nonce", claim.powNonce); put("sig", claim.signatureHex)
                                            }.toString()
                                            LocalDb.enqueueOutboxJson(json, nowSec)
                                        }
                                    }
                                    pendingChallenge = null
                                    statusBanner = "SIM Bound & Profile Verified! Name queued for sync."
                                }
                            },
                            onRewardedDeepSync = {
                                PolicySafeAdsManager.showRewardedForDeepSync(this@MainActivity) {
                                    WorkManager.getInstance(this@MainActivity)
                                        .enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
                                    statusBanner = "Decentralized Nostr sync triggered."
                                }
                            },
                            onDeleteMyData = {
                                scope.launch {
                                    LocalDb.clearLocalProfileAndInvalidateSim()
                                    statusBanner = "Local profile & SIM binding erased."
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    private fun requestRole(role: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (!rm.isRoleHeld(role)) roleLauncher.launch(rm.createRequestRoleIntent(role))
        }
    }
}

@Composable
fun InfiGuardAdaptiveScreen(
    isExpanded: Boolean,
    hasTelephony: Boolean,
    sims: List<SimSlotOption>,
    pendingOtp: SimOtpVerifier.PendingOtpChallenge?,
    statusBanner: String?,
    onRequestCallScreening: () -> Unit,
    onRequestUssdGuard: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestContacts: () -> Unit,
    onScanScreenshot: () -> Unit,
    onStartSimOtp: (String) -> Unit,
    onConfirmSimOtp: (String, String, String, Boolean, SimSlotOption?) -> Unit,
    onRewardedDeepSync: () -> Unit,
    onDeleteMyData: () -> Unit
) {
    var displayName by remember { mutableStateOf("") }
    var phoneNumber by remember { mutableStateOf("") }
    var companyLocalOnly by remember { mutableStateOf("") }
    var otpInput by remember { mutableStateOf("") }
    var shareName by remember { mutableStateOf(false) }
    var contributeContacts by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<CallerSearchResult>>(emptyList()) }
    val searchScope = rememberCoroutineScope()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = if (isExpanded) Alignment.CenterHorizontally else Alignment.Start
    ) {
        Text("InfiGuard Decentralized Shield", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            label = { Text("Search Phone Number or Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                searchScope.launch { searchResults = CallerSearchEngine.search(searchQuery) }
            }) { Text("Search") }
            OutlinedButton(onClick = onRewardedDeepSync) { Text("Deep Search (Ad)") }
        }
        searchResults.forEach { item ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(item.matchedName, style = MaterialTheme.typography.titleSmall)
                    Text("${item.query} • ${item.statusLabel}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (statusBanner != null) {
            Text(statusBanner, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }

        if (hasTelephony) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRequestCallScreening) { Text("Call Shield") }
                Button(onClick = onRequestOverlay) { Text("Overlay") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRequestUssdGuard) { Text("USSD Guard") }
                OutlinedButton(onClick = onRequestContacts) { Text("Contacts") }
            }
        } else {
            Text("Tablet Mode: Scam Scanner & Community Lookup active", style = MaterialTheme.typography.bodyMedium)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onScanScreenshot) { Text("Scan Screenshot / QR") }
            OutlinedButton(onClick = onRewardedDeepSync) { Text("Deep Sync") }
            OutlinedButton(onClick = onDeleteMyData) { Text("Delete Data") }
        }

        HorizontalDivider()
        Text("Local-Only Profile (Only Name Syncs)", style = MaterialTheme.typography.titleMedium)

        if (sims.isNotEmpty()) {
            Text("Detected SIMs: ${sims.joinToString { it.carrierLabel }}", style = MaterialTheme.typography.bodySmall)
        }

        OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("Public Display Name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = phoneNumber, onValueChange = { phoneNumber = it }, label = { Text("Phone (+91...)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = companyLocalOnly, onValueChange = { companyLocalOnly = it }, label = { Text("Company / Bio (Stays on Device)") }, modifier = Modifier.fillMaxWidth())

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = shareName, onCheckedChange = { shareName = it })
            Text("Sync display name only after SIM OTP")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = contributeContacts, onCheckedChange = { contributeContacts = it })
            Text("Opt-in: Share anonymized contact names")
        }

        Button(
            onClick = { if (phoneNumber.isNotBlank()) onStartSimOtp(phoneNumber.trim()) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("1. Send SIM Loopback OTP")
        }

        if (pendingOtp != null) {
            OutlinedTextField(value = otpInput, onValueChange = { otpInput = it }, label = { Text("Enter 6-digit OTP") }, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = { onConfirmSimOtp(otpInput, displayName, companyLocalOnly, shareName, sims.firstOrNull()) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("2. Verify OTP & Bind SIM")
            }
        }
    }
}
