package com.infiguard.app

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.infiguard.app.ads.PolicySafeAdsManager
import com.infiguard.app.ads.TestBannerAd
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.data.CallHistoryEntity
import com.infiguard.app.data.LocalDb
import com.infiguard.app.data.LocalProfileEntity
import com.infiguard.app.data.PendingApprovalEntity
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.fast.FastPrefixGate
import com.infiguard.app.profile.*
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.screening.CallerSearchResult
import com.infiguard.app.security.OfflinePhishingGuard
import com.infiguard.app.security.ScreenshotQrScamScanner
import com.infiguard.app.sync.ContactBookSyncHelper
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.launch
import org.json.JSONObject

private val InfiDarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF062033),
    secondary = Color(0xFF10B981),
    background = Color(0xFF0B1220),
    surface = Color(0xFF131D31),
    surfaceVariant = Color(0xFF1B2842),
    onBackground = Color(0xFFF1F5F9),
    onSurface = Color(0xFFF1F5F9),
    error = Color(0xFFEF4444)
)

class MainActivity : FragmentActivity() {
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
            MaterialTheme(colorScheme = InfiDarkColors) {
                var selectedTab by remember { mutableIntStateOf(0) }
                var showContactsDisclosure by remember { mutableStateOf(false) }
                var scanResultText by remember { mutableStateOf<String?>(null) }
                var statusBanner by remember { mutableStateOf<String?>(null) }
                var recentCalls by remember { mutableStateOf<List<CallHistoryEntity>>(emptyList()) }
                var savedProfile by remember { mutableStateOf<LocalProfileEntity?>(null) }
                val scope = rememberCoroutineScope()

                LaunchedEffect(selectedTab) {
                    recentCalls = LocalDb.getRecentScreenedCalls()
                    savedProfile = runCatching { LocalDb.getProfile() }.getOrNull()
                }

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
                        title = { Text("Contacts & SIM Disclosure") },
                        text = {
                            Text(
                                "InfiGuard reads Contacts locally in RAM so saved contacts are never blocked. " +
                                "Your raw phonebook is never uploaded. Opting in to Community Sync shares only salted Argon2id hashes and sanitized labels."
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                showContactsDisclosure = false
                                permLauncher.launch(arrayOf(
                                    Manifest.permission.READ_CONTACTS,
                                    Manifest.permission.READ_PHONE_STATE,
                                    Manifest.permission.READ_PHONE_NUMBERS
                                ))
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
                        confirmButton = {
                            Button(onClick = {
                                scanResultText = null
                                PolicySafeAdsManager.showInterstitialIfReady(this@MainActivity)
                            }) { Text("OK") }
                        }
                    )
                }

                Scaffold(
                    bottomBar = {
                        Column {
                            NavigationBar(containerColor = Color(0xFF0F172A)) {
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    icon = { Icon(Icons.Rounded.Shield, contentDescription = "Shield") },
                                    label = { Text("Shield") }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = { selectedTab = 1 },
                                    icon = { Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Scanner") },
                                    label = { Text("Scanner") }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 2,
                                    onClick = { selectedTab = 2 },
                                    icon = { Icon(Icons.Rounded.Person, contentDescription = "Profile") },
                                    label = { Text("Profile") }
                                )
                            }
                            TestBannerAd()
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                        when (selectedTab) {
                            0 -> ShieldAndSearchTab(
                                hasTelephony = hasTelephony,
                                recentCalls = recentCalls,
                                statusBanner = statusBanner,
                                onRequestCallScreening = { requestRole(RoleManager.ROLE_CALL_SCREENING) },
                                onRequestUssdGuard = { requestRole(RoleManager.ROLE_CALL_REDIRECTION) },
                                onRequestOverlay = {
                                    if (!Settings.canDrawOverlays(this@MainActivity)) {
                                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                                    }
                                },
                                onRequestContacts = { showContactsDisclosure = true },
                                onRewardedDeepSync = {
                                    PolicySafeAdsManager.showRewardedForDeepSync(this@MainActivity) {
                                        WorkManager.getInstance(this@MainActivity)
                                            .enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
                                        statusBanner = "Deep Sync started over decentralized relays."
                                    }
                                }
                            )
                            1 -> ScamScannerTab(
                                onScanScreenshot = { imagePicker.launch("image/*") }
                            )
                            2 -> ProfileAndSimTab(
                                sims = if (hasTelephony) SimBindingManager.getActiveSims(this@MainActivity) else emptyList(),
                                savedProfile = savedProfile,
                                statusBanner = statusBanner,
                                onBindVerifiedSim = { rawPhone, name, company, shareName, sim ->
                                    val verifiedE164 = SimOtpVerifier.verifyStrictCarrierSimMatch(sim, rawPhone)
                                    if (verifiedE164 == null) {
                                        statusBanner = "SIM number did not match. Grant Phone permission or use Tier 2 Peer Vouching below."
                                        return@ProfileAndSimTab
                                    }
                                    BiometricLockHelper.authenticateForSimBind(
                                        activity = this@MainActivity,
                                        onFailure = { msg -> statusBanner = msg },
                                        onSuccess = {
                                            val nowSec = System.currentTimeMillis() / 1000L
                                            scope.launch {
                                                val pubHex = KeyManager.getPubKeyHex(applicationContext)
                                                val priv = KeyManager.getPrivateKey(applicationContext)
                                                val fp = sim?.let { SimBindingManager.computeSimFingerprint(it, verifiedE164, pubHex) }
                                                val entity = LocalProfileEntity(
                                                    displayName = name.ifBlank { "InfiGuard User" },
                                                    phoneE164 = verifiedE164,
                                                    company = company.ifBlank { null },
                                                    jobTitle = null, email = null, avatarLocalUri = null,
                                                    boundSubId = sim?.subscriptionId, boundSlotIndex = sim?.slotIndex,
                                                    simFingerprint = fp, isPhoneVerified = true, verifiedAt = nowSec,
                                                    shareNamePublicly = shareName, updatedAt = nowSec
                                                )
                                                LocalDb.saveProfile(entity)
                                                savedProfile = entity
                                                if (shareName) {
                                                    val claim = ProfileNameSync.createNameBroadcast(
                                                        LocalUserProfile(entity.displayName, verifiedE164, company, shareNamePublicly = true),
                                                        seq = nowSec, timestampSec = nowSec, pubKeyHex = pubHex, privateKey32Bytes = priv
                                                    )
                                                    if (claim != null) {
                                                        val p20 = FastPrefixGate().prefix20(verifiedE164)
                                                        val json = JSONObject().apply {
                                                            put("type", "name"); put("hash", claim.numberHash); put("p20", p20)
                                                            put("name", claim.displayName); put("seq", claim.seq)
                                                            put("ts", claim.timestampSec); put("pk", claim.pubKeyHex)
                                                            put("nonce", claim.powNonce); put("sig", claim.signatureHex)
                                                        }.toString()
                                                        LocalDb.enqueueOutboxJson(json, nowSec)
                                                    }
                                                }
                                                val trust = SimTenureTracker.computeTrustWeight(nowSec, nowSec)
                                                statusBanner = "Biometric + SIM Verified! Tenure Trust: ${"%.2f".format(trust)}"
                                            }
                                        }
                                    )
                                },
                                onRewardedBookSync = { optedIn ->
                                    PolicySafeAdsManager.showRewardedForDeepSync(this@MainActivity) {
                                        scope.launch {
                                            val synced = if (optedIn) ContactBookSyncHelper.syncOptedInContactsToOutbox(applicationContext) else 0
                                            WorkManager.getInstance(this@MainActivity)
                                                .enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
                                            statusBanner = "Synced $synced opted-in contact tags + profile name via Nostr!"
                                        }
                                    }
                                },
                                onDeleteMyData = {
                                    scope.launch {
                                        LocalDb.clearLocalProfileAndInvalidateSim()
                                        savedProfile = null
                                        recentCalls = emptyList()
                                        statusBanner = "All local profile data & SIM binding erased."
                                    }
                                }
                            )
                        }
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
fun ShieldAndSearchTab(
    hasTelephony: Boolean,
    recentCalls: List<CallHistoryEntity>,
    statusBanner: String?,
    onRequestCallScreening: () -> Unit,
    onRequestUssdGuard: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestContacts: () -> Unit,
    onRewardedDeepSync: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<CallerSearchResult>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE) }
    var strictMode by remember { mutableStateOf(prefs.getBoolean("strict_mode", false)) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(listOf(Color(0xFF1D4ED8), Color(0xFF0EA5E9))),
                    shape = RoundedCornerShape(20.dp)
                )
                .padding(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("InfiGuard Active", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                Text(
                    "Zero-Server • Encrypted • ${ContactAllowlistCache.sortedIndex.size} Contacts Cached",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFE0F2FE)
                )
            }
        }

        if (statusBanner != null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A5F)), shape = RoundedCornerShape(12.dp)) {
                Text(statusBanner, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBAE6FD))
            }
        }

        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Caller & Number Lookup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Enter +91 number or name...") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { scope.launch { searchResults = CallerSearchEngine.search(searchQuery) } },
                        modifier = Modifier.weight(1f)
                    ) { Text("Search") }
                    OutlinedButton(
                        onClick = onRewardedDeepSync,
                        modifier = Modifier.weight(1f)
                    ) { Text("Deep Search (Ad)") }
                }
                searchResults.forEach { item ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(12.dp)) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(item.matchedName, fontWeight = FontWeight.Bold)
                            Text("${item.query} • ${item.statusLabel}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Strict Spam Block", fontWeight = FontWeight.SemiBold)
                    Text("Auto-block suspected spam & fake 1600 bank calls", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                }
                Switch(checked = strictMode, onCheckedChange = {
                    strictMode = it
                    prefs.edit().putBoolean("strict_mode", it).apply()
                })
            }
        }

        if (hasTelephony) {
            Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Protection Permissions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onRequestCallScreening, modifier = Modifier.weight(1f)) { Text("Call Shield") }
                        Button(onClick = onRequestOverlay, modifier = Modifier.weight(1f)) { Text("Overlay") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onRequestUssdGuard, modifier = Modifier.weight(1f)) { Text("USSD Guard") }
                        OutlinedButton(onClick = onRequestContacts, modifier = Modifier.weight(1f)) { Text("Contacts") }
                    }
                }
            }
        }

        Text("Recent Screened Calls", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (recentCalls.isEmpty()) {
            Text("No unknown calls screened yet.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
        } else {
            recentCalls.forEach { call ->
                Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(call.displayName, fontWeight = FontWeight.SemiBold)
                            Text("${call.phoneE164} • ${call.reason}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                call.verdict,
                                color = if (call.verdict == "AUTO_BLOCK") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            IconButton(onClick = { LocalDb.addLocalBlockAsync(call.phoneE164) }) {
                                Icon(Icons.Rounded.Block, contentDescription = "Block", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ScamScannerTab(onScanScreenshot: () -> Unit) {
    var urlInput by remember { mutableStateOf("") }
    var urlResult by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Offline Scam & Phishing Shield", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Screenshot & QR Scanner (ML Kit)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("Detect fake UPI QR collect traps, digital arrest notices, and phishing links completely offline.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                Button(onClick = onScanScreenshot, modifier = Modifier.fillMaxWidth()) {
                    Text("Pick Screenshot / QR Image")
                }
            }
        }

        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Offline Link Inspector", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("Paste suspicious URL (https://...)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { clipboard.getText()?.text?.let { urlInput = it } },
                        modifier = Modifier.weight(1f)
                    ) { Text("Paste Link") }
                    Button(
                        onClick = {
                            if (urlInput.isNotBlank()) {
                                urlResult = "Verdict: ${OfflinePhishingGuard.inspectUrl(urlInput)}"
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Check Offline") }
                }
                if (urlResult != null) {
                    Text(urlResult!!, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun ProfileAndSimTab(
    sims: List<SimSlotOption>,
    savedProfile: LocalProfileEntity?,
    statusBanner: String?,
    onBindVerifiedSim: (String, String, String, Boolean, SimSlotOption?) -> Unit,
    onRewardedBookSync: (Boolean) -> Unit,
    onDeleteMyData: () -> Unit
) {
    var displayName by remember { mutableStateOf(savedProfile?.displayName ?: "") }
    var phoneNumber by remember { mutableStateOf(savedProfile?.phoneE164 ?: "") }
    var companyLocalOnly by remember { mutableStateOf(savedProfile?.company ?: "") }
    var shareName by remember { mutableStateOf(savedProfile?.shareNamePublicly ?: false) }
    var contributeContacts by remember { mutableStateOf(false) }
    var selectedSimIdx by remember { mutableIntStateOf(0) }
    var friendVouchUri by remember { mutableStateOf("") }
    var myVouchCode by remember { mutableStateOf<String?>(null) }
    val vouchScope = rememberCoroutineScope()
    val ctxProfile = LocalContext.current
    val guardianId = remember { KeyManager.getPubKeyHex(ctxProfile).take(16).uppercase() }
    var founderTapCount by remember { mutableIntStateOf(0) }
    var showFounderDialog by remember { mutableStateOf(false) }
    var founderPassInput by remember { mutableStateOf("") }
    var founderMsg by remember { mutableStateOf<String?>(null) }

    if (showFounderDialog) {
        AlertDialog(
            onDismissRequest = { showFounderDialog = false; founderPassInput = "" },
            title = { Text("Genesis Verification") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Enter your private founder key to bootstrap initial verification.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = founderPassInput,
                        onValueChange = { founderPassInput = it },
                        label = { Text("Private Key") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (founderMsg != null) {
                        Text(founderMsg!!, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (FounderBootstrap.verifyFounderPassphrase(founderPassInput) && phoneNumber.isNotBlank()) {
                        vouchScope.launch {
                            val norm = SimOtpVerifier.normalizeInput(phoneNumber)
                            val nowSec = System.currentTimeMillis() / 1000L
                            val pubHex = KeyManager.getPubKeyHex(ctxProfile)
                            val priv = KeyManager.getPrivateKey(ctxProfile)
                            val sim = sims.getOrNull(selectedSimIdx)
                            val fp = sim?.let { SimBindingManager.computeSimFingerprint(it, norm, pubHex) }
                            LocalDb.saveProfile(
                                LocalProfileEntity(
                                    displayName = displayName.ifBlank { "InfiGuard Founder" },
                                    phoneE164 = norm, company = companyLocalOnly.ifBlank { null },
                                    jobTitle = null, email = null, avatarLocalUri = null,
                                    boundSubId = sim?.subscriptionId, boundSlotIndex = sim?.slotIndex,
                                    simFingerprint = fp, isPhoneVerified = true, verifiedAt = nowSec,
                                    shareNamePublicly = shareName, updatedAt = nowSec
                                )
                            )
                            if (shareName) {
                                val claim = ProfileNameSync.createNameBroadcast(
                                    LocalUserProfile(displayName.ifBlank { "InfiGuard Founder" }, norm, companyLocalOnly, shareNamePublicly = true),
                                    seq = nowSec, timestampSec = nowSec, pubKeyHex = pubHex, privateKey32Bytes = priv
                                )
                                if (claim != null) {
                                    val p20 = FastPrefixGate().prefix20(norm)
                                    val json = JSONObject().apply {
                                        put("type", "name"); put("hash", claim.numberHash); put("p20", p20)
                                        put("name", claim.displayName); put("seq", claim.seq)
                                        put("ts", claim.timestampSec); put("pk", claim.pubKeyHex)
                                        put("nonce", claim.powNonce); put("sig", claim.signatureHex)
                                    }.toString()
                                    LocalDb.enqueueOutboxJson(json, nowSec)
                                }
                            }
                            founderMsg = "Genesis verified! You can now approve friends."
                            showFounderDialog = false
                            founderPassInput = ""
                        }
                    } else {
                        founderMsg = if (phoneNumber.isBlank()) "Enter your phone number first." else "Invalid private key."
                    }
                }) { Text("Unlock") }
            },
            dismissButton = {
                TextButton(onClick = { showFounderDialog = false; founderPassInput = "" }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "Local Profile & SIM Binding",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable {
                founderTapCount++
                if (founderTapCount >= 7) {
                    founderTapCount = 0
                    showFounderDialog = true
                }
            }
        )
        if (statusBanner != null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A5F)), shape = RoundedCornerShape(12.dp)) {
                Text(statusBanner, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBAE6FD))
            }
        }

        if (savedProfile?.isPhoneVerified == true) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF064E3B)), shape = RoundedCornerShape(12.dp)) {
                Text(
                    "SIM Bound & Verified: ${savedProfile.phoneE164} (SIM ${(savedProfile.boundSlotIndex ?: 0) + 1})",
                    modifier = Modifier.padding(12.dp), color = Color(0xFFA7F3D0), fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (sims.isNotEmpty()) {
            Text("Select SIM to Bind:", style = MaterialTheme.typography.labelLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                sims.forEachIndexed { idx, sim ->
                    FilterChip(
                        selected = selectedSimIdx == idx,
                        onClick = { selectedSimIdx = idx },
                        label = { Text(sim.carrierLabel) }
                    )
                }
            }
        }

        OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("Public Display Name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = phoneNumber, onValueChange = { phoneNumber = it }, label = { Text("Phone (10-digit or +91...)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = companyLocalOnly, onValueChange = { companyLocalOnly = it }, label = { Text("Company / Bio (Local Only)") }, modifier = Modifier.fillMaxWidth())

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = shareName, onCheckedChange = { shareName = it })
            Text("Opt-in: Sync my display name after SIM verification", style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = contributeContacts, onCheckedChange = { contributeContacts = it })
            Text("Opt-in: Sync hashed contact labels to community", style = MaterialTheme.typography.bodySmall)
        }

        Button(
            onClick = {
                if (phoneNumber.isNotBlank()) {
                    onBindVerifiedSim(phoneNumber, displayName, companyLocalOnly, shareName, sims.getOrNull(selectedSimIdx))
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Verify & Bind to Active SIM") }

        // Contact Approval Verification: find verified contacts & approve incoming requests
        var verifiedContacts by remember { mutableStateOf<List<VerifiedContactItem>>(emptyList()) }
        var pendingApprovals by remember { mutableStateOf<List<PendingApprovalEntity>>(emptyList()) }
        val approvalScope = rememberCoroutineScope()

        LaunchedEffect(Unit) {
            verifiedContacts = ContactApprovalManager.findVerifiedContacts(ctxProfile)
            pendingApprovals = LocalDb.getPendingApprovals()
        }

        Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Verified Contacts Approval (₹0)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                if (pendingApprovals.isNotEmpty()) {
                    Text("Incoming Approval Requests:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
                    pendingApprovals.forEach { req ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(req.fromName, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            Button(onClick = {
                                approvalScope.launch {
                                    ContactApprovalManager.approvePendingRequest(ctxProfile, req)
                                    pendingApprovals = LocalDb.getPendingApprovals()
                                }
                            }) { Text("Approve") }
                        }
                    }
                }
                if (verifiedContacts.isEmpty()) {
                    Text("No verified contacts synced yet. Tap Deep Sync first.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                } else {
                    verifiedContacts.forEach { contact ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(contact.displayName, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            OutlinedButton(onClick = {
                                approvalScope.launch {
                                    if (phoneNumber.isNotBlank()) {
                                        val norm = SimOtpVerifier.normalizeInput(phoneNumber)
                                        LocalDb.saveProfile(
                                            LocalProfileEntity(
                                                displayName = displayName.ifBlank { "InfiGuard User" },
                                                phoneE164 = norm, company = companyLocalOnly.ifBlank { null },
                                                jobTitle = null, email = null, avatarLocalUri = null,
                                                boundSubId = sims.getOrNull(selectedSimIdx)?.subscriptionId,
                                                boundSlotIndex = sims.getOrNull(selectedSimIdx)?.slotIndex,
                                                simFingerprint = null, isPhoneVerified = false, verifiedAt = null,
                                                shareNamePublicly = shareName, updatedAt = System.currentTimeMillis() / 1000L
                                            )
                                        )
                                        ContactApprovalManager.sendApprovalRequest(ctxProfile, norm, displayName, contact)
                                    }
                                }
                            }) { Text("Request") }
                        }
                    }
                }
            }
        }

        Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tier 2: Peer Vouching (₹0 Fallback)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.secondary)
                if (myVouchCode != null) {
                    Text(myVouchCode!!, style = MaterialTheme.typography.bodySmall, color = Color(0xFFBAE6FD))
                }
                OutlinedButton(
                    onClick = {
                        vouchScope.launch {
                            if (phoneNumber.isNotBlank()) {
                                myVouchCode = PeerVouchManager.buildMyVouchShareCode(ctxProfile, SimOtpVerifier.normalizeInput(phoneNumber))
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Generate My Peer Vouch Code") }
                OutlinedTextField(
                    value = friendVouchUri,
                    onValueChange = { friendVouchUri = it },
                    label = { Text("Paste friend's infiguard://vouch?... code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        vouchScope.launch {
                            PeerVouchManager.vouchForPeerUri(ctxProfile, friendVouchUri.trim())
                            friendVouchUri = ""
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Sign & Vouch for Friend") }
            }
        }

        HorizontalDivider()
        Button(
            onClick = { onRewardedBookSync(contributeContacts) },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
        ) { Text("Sync Log Book & Name (Watch Ad)") }

        Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("Family Guardian Key ID", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(guardianId, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                Text("Share this ID with family to receive E2EE scam alerts.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
            }
        }

        OutlinedButton(onClick = onDeleteMyData, modifier = Modifier.fillMaxWidth()) {
            Text("Delete All Local Data & Unlist")
        }
    }
}
