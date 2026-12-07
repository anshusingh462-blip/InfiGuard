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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.infiguard.app.ads.PolicySafeAdsManager
import com.infiguard.app.ads.PopupNativeAd
import com.infiguard.app.ads.TestBannerAd
import com.infiguard.app.crypto.KeyManager
import com.infiguard.app.crypto.NumberHasher
import com.infiguard.app.data.CallHistoryEntity
import com.infiguard.app.data.CallLogSyncHelper
import com.infiguard.app.data.EncryptedBackupManager
import com.infiguard.app.data.CallNoteEntity
import com.infiguard.app.data.ScamCategoryStat
import com.infiguard.app.data.SpamStats
import com.infiguard.app.data.LocalDb
import com.infiguard.app.data.LocalProfileEntity
import com.infiguard.app.fast.ContactAllowlistCache
import com.infiguard.app.fast.FastNumberIndex
import com.infiguard.app.fast.FastPrefixGate
import com.infiguard.app.profile.*
import com.infiguard.app.consensus.CallVerdict
import com.infiguard.app.screening.CallSessionTracker
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.screening.CallerSearchResult
import com.infiguard.app.screening.QuietHoursHelper
import com.infiguard.app.screening.TelecomCircleLookup
import com.infiguard.app.security.FamilyGuardianMesh
import com.infiguard.app.security.DigitalArrestGuard
import com.infiguard.app.security.OfflinePhishingGuard
import com.infiguard.app.security.TraiDndHelper
import com.infiguard.app.security.PairedGuardian
import com.infiguard.app.security.ScreenshotQrScamScanner
import com.infiguard.app.sync.ContactBookSyncHelper
import com.infiguard.app.sync.IncomingBeaconCache
import com.infiguard.app.sync.NostrEventSigner
import com.infiguard.app.sync.NostrRelayPool
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private var onPermissionsUpdated: (() -> Unit)? = null
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onPermissionsUpdated?.invoke() }
    private var onGoogleAccountPicked: ((String) -> Unit)? = null
    private val googleSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        GoogleAccountHelper.extractGoogleEmail(res.data)?.let { email -> onGoogleAccountPicked?.invoke(email) }
    }
    private var onScanImagePicked: ((Uri) -> Unit)? = null
    private val imagePicker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onScanImagePicked?.invoke(uri)
    }
    private var onGuardianQrUriPicked: ((Uri) -> Unit)? = null
    private val guardianQrGalleryLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) onGuardianQrUriPicked?.invoke(uri)
    }
    private var onGuardianQrCameraBitmap: ((android.graphics.Bitmap) -> Unit)? = null
    private val guardianQrCameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
        if (bmp != null) onGuardianQrCameraBitmap?.invoke(bmp)
    }
    private var onBackupExportUri: ((Uri) -> Unit)? = null
    private val backupExportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) onBackupExportUri?.invoke(uri)
    }
    private var onBackupImportUri: ((Uri) -> Unit)? = null
    private val backupImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onBackupImportUri?.invoke(uri)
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
                var showContactSyncConfirm by remember { mutableStateOf(false) }
                var inspectedCallResult by remember { mutableStateOf<CallerSearchResult?>(null) }
                var deepSearchPopupResults by remember { mutableStateOf<List<CallerSearchResult>?>(null) }
                var boostActive by remember { mutableStateOf(PolicySafeAdsManager.isBoostActive(applicationContext)) }
                var boostRemaining by remember { mutableStateOf(PolicySafeAdsManager.getBoostRemainingText(applicationContext)) }
                var showGuardianQrDialog by remember { mutableStateOf(false) }
                var showGuardianScanChooser by remember { mutableStateOf(false) }
                var pairedGuardian by remember { mutableStateOf(FamilyGuardianMesh.getPairedGuardian(applicationContext)) }
                var scamWaves by remember { mutableStateOf<List<ScamCategoryStat>>(emptyList()) }
                var backupDialogMode by remember { mutableStateOf<String?>(null) } // "export" or "import"
                var pendingBackupPassphrase by remember { mutableStateOf("") }
                var spamStats by remember { mutableStateOf(SpamStats(0, 0, 0)) }
                var showBlocklistManager by remember { mutableStateOf(false) }
                var showVipNotesManager by remember { mutableStateOf(false) }
                var seniorMode by remember { mutableStateOf(getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE).getBoolean("senior_mode", false)) }
                var scanResultText by remember { mutableStateOf<String?>(null) }
                var statusBanner by remember { mutableStateOf<String?>(null) }
                var recentCalls by remember { mutableStateOf<List<CallHistoryEntity>>(emptyList()) }
                var savedProfile by remember { mutableStateOf<LocalProfileEntity?>(null) }
                var activeSims by remember { mutableStateOf(if (hasTelephony) SimBindingManager.getActiveSims(this@MainActivity) else emptyList()) }
                var profileLoaded by remember { mutableStateOf(false) }
                var verifiedGoogleEmail by remember { mutableStateOf<String?>(null) }
                val isActivated = savedProfile?.isPhoneVerified == true || !savedProfile?.googleEmail.isNullOrBlank()
                val scope = rememberCoroutineScope()

                onPermissionsUpdated = {
                    if (hasTelephony) activeSims = SimBindingManager.getActiveSims(this@MainActivity)
                    scope.launch(Dispatchers.IO) { ContactAllowlistCache.refreshAsync(applicationContext) }
                    scope.launch { recentCalls = CallLogSyncHelper.loadMergedCallLog(applicationContext) }
                }
                LaunchedEffect(Unit) {
                    if (hasTelephony) activeSims = SimBindingManager.getActiveSims(this@MainActivity)
                    if (androidx.core.content.ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                        withContext(Dispatchers.IO) { ContactAllowlistCache.refreshAsync(applicationContext) }
                    }
                    boostActive = PolicySafeAdsManager.isBoostActive(applicationContext)
                    boostRemaining = PolicySafeAdsManager.getBoostRemainingText(applicationContext)
                    scamWaves = LocalDb.getTopScamWaves()
                    spamStats = LocalDb.getSpamStats(applicationContext)
                    if (selectedTab == 1 || recentCalls.isEmpty()) { recentCalls = CallLogSyncHelper.loadMergedCallLog(applicationContext) }
                    savedProfile = runCatching { LocalDb.getProfile() }.getOrNull()
                    if (verifiedGoogleEmail == null) verifiedGoogleEmail = savedProfile?.googleEmail
                    if (savedProfile?.isPhoneVerified != true && savedProfile?.googleEmail.isNullOrBlank()) {
                        selectedTab = 4
                    }
                    profileLoaded = true
                }
                LaunchedEffect(selectedTab) {
                    boostActive = PolicySafeAdsManager.isBoostActive(applicationContext)
                    boostRemaining = PolicySafeAdsManager.getBoostRemainingText(applicationContext)
                    scamWaves = LocalDb.getTopScamWaves()
                    spamStats = LocalDb.getSpamStats(applicationContext)
                    if (selectedTab == 1 || recentCalls.isEmpty()) { recentCalls = CallLogSyncHelper.loadMergedCallLog(applicationContext) }
                    savedProfile = runCatching { LocalDb.getProfile() }.getOrNull()
                    if (verifiedGoogleEmail == null) verifiedGoogleEmail = savedProfile?.googleEmail
                }

                onGoogleAccountPicked = { email ->
                    verifiedGoogleEmail = email
                    statusBanner = "Google Sign-In verified: $email. Now bind your SIM to activate all features."
                }
                onScanImagePicked = { uri ->
                    scope.launch {
                        LocalDb.incrementScanCounter(applicationContext)
                        val res = ScreenshotQrScamScanner.scanImage(applicationContext, uri)
                        spamStats = LocalDb.getSpamStats(applicationContext)
                        scanResultText = "Risk: ${res.riskLevel}\n" +
                            (if (res.findings.isEmpty()) "No obvious scam indicators." else res.findings.joinToString("\n• ", "• "))
                    }
                }
                onGuardianQrUriPicked = { uri ->
                    scope.launch {
                        val raw = withContext(Dispatchers.IO) { FamilyGuardianMesh.scanQrFromUri(applicationContext, uri) }
                        val paired = raw?.let { FamilyGuardianMesh.pairGuardianFromQr(applicationContext, it) }
                        if (paired != null) {
                            pairedGuardian = paired
                            statusBanner = "Paired with Family Guardian: ${paired.name} (${paired.id})"
                        } else {
                            statusBanner = "Invalid Family Guardian QR code."
                        }
                    }
                }
                onBackupExportUri = { uri ->
                    scope.launch {
                        val ok = EncryptedBackupManager.exportToUri(applicationContext, uri, pendingBackupPassphrase)
                        pendingBackupPassphrase = ""
                        statusBanner = if (ok) "Encrypted .infiguard backup exported." else "Backup export failed (min 4-char passphrase)."
                    }
                }
                onBackupImportUri = { uri ->
                    scope.launch {
                        val count = EncryptedBackupManager.importFromUri(applicationContext, uri, pendingBackupPassphrase)
                        pendingBackupPassphrase = ""
                        statusBanner = if (count >= 0) "Restored $count encrypted vault entries." else "Invalid passphrase or backup file."
                    }
                }
                onGuardianQrCameraBitmap = { bmp ->
                    scope.launch {
                        val raw = withContext(Dispatchers.IO) { FamilyGuardianMesh.scanQrFromBitmap(bmp) }
                        val paired = raw?.let { FamilyGuardianMesh.pairGuardianFromQr(applicationContext, it) }
                        if (paired != null) {
                            pairedGuardian = paired
                            statusBanner = "Paired with Family Guardian: ${paired.name} (${paired.id})"
                        } else {
                            statusBanner = "Could not detect a valid Family Guardian QR code."
                        }
                    }
                }



                val unblockWithRewardedAd: (String, () -> Unit) -> Unit = { targetNum, onUnblocked ->
                    val runUnblock = {
                        scope.launch(Dispatchers.IO) {
                            LocalDb.unblockNumber(targetNum)
                            withContext(Dispatchers.Main) {
                                onUnblocked()
                                statusBanner = "Unblocked $targetNum on your mobile only."
                            }
                        }
                        Unit
                    }
                    if (PolicySafeAdsManager.isBoostActive(applicationContext)) {
                        runUnblock()
                    } else {
                        PolicySafeAdsManager.showRewardedForDeepSync(
                            activity = this@MainActivity,
                            onRewardEarned = { runUnblock() },
                            onAdDismissedWithoutReward = {
                                statusBanner = "Complete the Rewarded Ad to unblock $targetNum on your device."
                            }
                        )
                    }
                }

                val inspectUnknownNumberWithAd: (String) -> Unit = { phoneE164 ->
                    if (!isActivated) {
                        selectedTab = 4
                        statusBanner = "Please activate InfiGuard in Profile first."
                    } else {
                        val prefetchJob = scope.async(Dispatchers.IO) {
                            val targetHash = NumberHasher.normalizeToE164(phoneE164)?.let { NumberHasher.hashE164(it) }
                            if (targetHash != null) {
                                NostrRelaySyncWorker.fastSearch(applicationContext, targetHash)
                            }
                            CallerSearchEngine.search(phoneE164, bypassHotCache = true).firstOrNull()
                                ?: CallerSearchResult(phoneE164, "Unknown Number", "No directory match found")
                        }
                        if (PolicySafeAdsManager.isBoostActive(applicationContext)) {
                            scope.launch {
                                inspectedCallResult = prefetchJob.await()
                                statusBanner = "Ad-Free Boost lookup complete for $phoneE164."
                            }
                        } else {
                            PolicySafeAdsManager.showRewardedForDeepSync(
                                activity = this@MainActivity,
                                onRewardEarned = {
                                    scope.launch {
                                        inspectedCallResult = prefetchJob.await()
                                        statusBanner = "Lookup complete for $phoneE164."
                                    }
                                },
                                onAdDismissedWithoutReward = {
                                    prefetchJob.cancel()
                                    statusBanner = "Complete the ad to view caller information."
                                }
                            )
                        }
                    }
                }

                if (showContactsDisclosure) {
                    AlertDialog(
                        onDismissRequest = { showContactsDisclosure = false },
                        title = { Text("Contacts, Call Log & SIM Disclosure") },
                        text = {
                            Text(
                                "InfiGuard reads Contacts and Call Log locally on your device so saved contacts are never blocked and recent unknown numbers appear in your in-app Call Log. " +
                                "Your raw phonebook and call history are never uploaded."
                            )
                        },
                        confirmButton = {
                            Button(onClick = {
                                showContactsDisclosure = false
                                val perms = mutableListOf(
                                    Manifest.permission.READ_CONTACTS,
                                    Manifest.permission.READ_CALL_LOG,
                                    Manifest.permission.READ_PHONE_STATE,
                                    Manifest.permission.READ_PHONE_NUMBERS
                                )
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    perms += Manifest.permission.POST_NOTIFICATIONS
                                }
                                permLauncher.launch(perms.toTypedArray())
                            }) { Text("Allow") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showContactsDisclosure = false }) { Text("Deny") }
                        }
                    )
                }


                if (showContactSyncConfirm) {
                    AlertDialog(
                        onDismissRequest = { showContactSyncConfirm = false },
                        title = { Text("Confirm Contact Sync") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "InfiGuard will refresh your local contact cache and share only salted Argon2id number hashes " +
                                    "with sanitized labels to the decentralized Nostr directory. Raw phone numbers are never uploaded."
                                )
                                PopupNativeAd()
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                showContactSyncConfirm = false
                                val hasContacts = androidx.core.content.ContextCompat.checkSelfPermission(
                                    this@MainActivity, Manifest.permission.READ_CONTACTS
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasContacts) {
                                    showContactsDisclosure = true
                                    statusBanner = "Please allow Contacts permission first, then tap Sync Contacts again."
                                } else {
                                    PolicySafeAdsManager.showRewardedForDeepSync(
                                        activity = this@MainActivity,
                                        onRewardEarned = {
                                            statusBanner = "Syncing contacts & directory over Nostr..."
                                            scope.launch {
                                                val (cached, queued, synced) = withContext(Dispatchers.IO) {
                                                    ContactAllowlistCache.refreshAsync(applicationContext)
                                                    val q = ContactBookSyncHelper.syncOptedInContactsToOutbox(applicationContext)
                                                    val s = NostrRelaySyncWorker.syncNow(applicationContext, forceFullSync = true)
                                                    Triple(ContactAllowlistCache.sortedIndex.size, q, s)
                                                }
                                                statusBanner = "Contacts synced: $cached cached, $queued queued, $synced relay records fetched."
                                            }
                                        }
                                    )
                                }
                            }) { Text("Confirm & Sync") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showContactSyncConfirm = false }) { Text("Cancel") }
                        }
                    )
                }


                if (inspectedCallResult != null) {
                    val info = inspectedCallResult!!
                    var noteDraft by remember(info.query) { mutableStateOf("") }
                    var vipState by remember(info.query) { mutableStateOf(false) }
                    var arrestNotice by remember(info.query) { mutableStateOf<String?>(null) }
                    LaunchedEffect(info.query) {
                        withContext(Dispatchers.IO) {
                            noteDraft = LocalDb.getCallNote(info.query) ?: ""
                            vipState = LocalDb.isWhitelisted(info.query)
                            arrestNotice = DigitalArrestGuard.buildSafetyWarningIfApplicable(
                                applicationContext,
                                info.query,
                                info.matchedName.contains("Unknown", ignoreCase = true) || info.statusLabel.contains("Spam", ignoreCase = true)
                            )
                        }
                    }
                    AlertDialog(
                        onDismissRequest = { inspectedCallResult = null },
                        title = { Text("Call Log • Caller Information") },
                        text = {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(info.matchedName, style = if (seniorMode) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("Number: ${info.query}", style = MaterialTheme.typography.bodyMedium)
                                Text("Status: ${info.statusLabel}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                if (info.details.isNotBlank()) {
                                    Text(info.details, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                                }
                                if (arrestNotice != null) {
                                    Text(arrestNotice!!, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFBBF24))
                                }
                                OutlinedTextField(
                                    value = noteDraft,
                                    onValueChange = { noteDraft = it.take(120) },
                                    label = { Text("Private Encrypted Note") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch(Dispatchers.IO) { LocalDb.saveCallNote(info.query, noteDraft) }
                                            statusBanner = "Encrypted note saved locally."
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Save Note") }
                                    OutlinedButton(
                                        onClick = {
                                            val next = !vipState
                                            vipState = next
                                            scope.launch(Dispatchers.IO) { LocalDb.setWhitelisted(info.query, next) }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text(if (vipState) "✓ VIP Allow" else "VIP Allow") }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { TraiDndHelper.open1909ComplaintDraft(this@MainActivity, info.query) }) {
                                        Text("1909 DND Draft")
                                    }
                                    TextButton(onClick = {
                                        val risky = info.statusLabel.contains("Spam", ignoreCase = true) || info.statusLabel.contains("Blocked", ignoreCase = true)
                                        if (risky) {
                                            statusBanner = "WhatsApp Warning: ${info.query} has spam/block reports!"
                                        } else {
                                            val digits = info.query.removePrefix("+")
                                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$digits")))
                                        }
                                    }) {
                                        Text("WhatsApp Check")
                                    }
                                }
                                if (!boostActive) {
                                    Spacer(Modifier.height(4.dp))
                                    PopupNativeAd()
                                }
                            }
                        },
                        confirmButton = {
                            Button(onClick = { inspectedCallResult = null }) { Text("Close") }
                        }
                    )
                }

                if (deepSearchPopupResults != null) {
                    val results = deepSearchPopupResults!!
                    AlertDialog(
                        onDismissRequest = { deepSearchPopupResults = null },
                        title = { Text("Deep Search Result") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                results.forEach { item ->
                                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(item.matchedName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                            Text("${item.query} • ${item.statusLabel}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                            if (item.details.isNotBlank()) {
                                                Text(item.details, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                                            }
                                        }
                                    }
                                }
                                if (!boostActive) {
                                    Spacer(Modifier.height(4.dp))
                                    PopupNativeAd()
                                }
                            }
                        },
                        confirmButton = {
                            Button(onClick = { deepSearchPopupResults = null }) { Text("Close") }
                        }
                    )
                }




                if (showBlocklistManager) {
                    var blockedNums by remember { mutableStateOf<List<String>>(emptyList()) }
                    var blockQuery by remember { mutableStateOf("") }
                    LaunchedEffect(Unit) { blockedNums = withContext(Dispatchers.IO) { LocalDb.getBlockedNumbers() } }
                    val filteredBlocks = blockedNums.filter { it.contains(blockQuery.trim(), ignoreCase = true) }
                    AlertDialog(
                        onDismissRequest = { showBlocklistManager = false },
                        title = { Text("Personal Blocklist (${blockedNums.size})") },
                        text = {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = blockQuery,
                                    onValueChange = { blockQuery = it },
                                    placeholder = { Text("Filter blocked number...") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (filteredBlocks.isEmpty()) {
                                    Text("No blocked numbers.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                                } else {
                                    filteredBlocks.forEach { num ->
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(num, style = MaterialTheme.typography.bodyMedium)
                                            TextButton(onClick = {
                                                unblockWithRewardedAd(num) {
                                                    scope.launch(Dispatchers.IO) {
                                                        blockedNums = LocalDb.getBlockedNumbers()
                                                        spamStats = LocalDb.getSpamStats(applicationContext)
                                                    }
                                                }
                                            }) { Text("Unblock (Ad)") }
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = { Button(onClick = { showBlocklistManager = false }) { Text("Done") } }
                    )
                }

                if (showVipNotesManager) {
                    var vips by remember { mutableStateOf<List<String>>(emptyList()) }
                    var notes by remember { mutableStateOf<List<CallNoteEntity>>(emptyList()) }
                    var filterQ by remember { mutableStateOf("") }
                    LaunchedEffect(Unit) {
                        withContext(Dispatchers.IO) {
                            vips = LocalDb.getAllWhitelistEntries()
                            notes = LocalDb.getAllCallNoteEntries()
                        }
                    }
                    AlertDialog(
                        onDismissRequest = { showVipNotesManager = false },
                        title = { Text("VIP Whitelist & Private Notes") },
                        text = {
                            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = filterQ,
                                    onValueChange = { filterQ = it },
                                    placeholder = { Text("Search VIP or notes...") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text("VIP Allowed (${vips.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                                vips.filter { it.contains(filterQ, ignoreCase = true) }.forEach { num ->
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(num, style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                LocalDb.setWhitelisted(num, false)
                                                vips = LocalDb.getAllWhitelistEntries()
                                            }
                                        }) { Text("Remove") }
                                    }
                                }
                                HorizontalDivider()
                                Text("Private Call Notes (${notes.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                                notes.filter { it.phoneE164.contains(filterQ, true) || it.note.contains(filterQ, true) }.forEach { item ->
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(item.phoneE164, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                            Text(item.note, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                                        }
                                        TextButton(onClick = {
                                            scope.launch(Dispatchers.IO) {
                                                LocalDb.deleteCallNote(item.phoneE164)
                                                notes = LocalDb.getAllCallNoteEntries()
                                            }
                                        }) { Text("Delete") }
                                    }
                                }
                            }
                        },
                        confirmButton = { Button(onClick = { showVipNotesManager = false }) { Text("Done") } }
                    )
                }

                if (backupDialogMode != null) {
                    val isExport = backupDialogMode == "export"
                    var passInput by remember { mutableStateOf("") }
                    AlertDialog(
                        onDismissRequest = { backupDialogMode = null },
                        title = { Text(if (isExport) "Export Encrypted Vault Backup" else "Import Encrypted Vault Backup") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Protects your Blocklist, VIP Whitelist, and Private Call Notes with Argon2id + AES-256-GCM.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF94A3B8)
                                )
                                OutlinedTextField(
                                    value = passInput,
                                    onValueChange = { passInput = it },
                                    label = { Text("Backup Passphrase (min 4 chars)") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        },
                        confirmButton = {
                            Button(
                                enabled = passInput.length >= 4,
                                onClick = {
                                    pendingBackupPassphrase = passInput
                                    backupDialogMode = null
                                    if (isExport) {
                                        backupExportLauncher.launch("infiguard_vault_backup.infiguard")
                                    } else {
                                        backupImportLauncher.launch(arrayOf("*/*"))
                                    }
                                }
                            ) { Text(if (isExport) "Choose File" else "Select Backup") }
                        },
                        dismissButton = {
                            TextButton(onClick = { backupDialogMode = null }) { Text("Cancel") }
                        }
                    )
                }

                if (showGuardianQrDialog) {
                    val qrBmp = remember(savedProfile) {
                        val payload = FamilyGuardianMesh.buildOwnQrPayload(
                            applicationContext,
                            savedProfile?.displayName ?: "Family Guardian"
                        )
                        FamilyGuardianMesh.generateQrBitmap(payload, 520)
                    }
                    AlertDialog(
                        onDismissRequest = { showGuardianQrDialog = false },
                        title = { Text("My Family Guardian QR") },
                        text = {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Image(
                                    bitmap = qrBmp.asImageBitmap(),
                                    contentDescription = "Family Guardian QR Code",
                                    modifier = Modifier.size(220.dp)
                                )
                                Text(
                                    "Key ID: ${FamilyGuardianMesh.getOwnGuardianId(applicationContext)}",
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Scan this QR from your family member's InfiGuard app to receive E2EE scam call alerts.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                        },
                        confirmButton = {
                            Button(onClick = { showGuardianQrDialog = false }) { Text("Done") }
                        }
                    )
                }

                if (showGuardianScanChooser) {
                    AlertDialog(
                        onDismissRequest = { showGuardianScanChooser = false },
                        title = { Text("Scan Family Guardian QR") },
                        text = { Text("Choose how to scan your family member's Guardian QR code:") },
                        confirmButton = {
                            Button(onClick = {
                                showGuardianScanChooser = false
                                guardianQrCameraLauncher.launch(null)
                            }) { Text("Camera") }
                        },
                        dismissButton = {
                            OutlinedButton(onClick = {
                                showGuardianScanChooser = false
                                guardianQrGalleryLauncher.launch("image/*")
                            }) { Text("Gallery Image") }
                        }
                    )
                }

                if (scanResultText != null) {
                    AlertDialog(
                        onDismissRequest = { scanResultText = null },
                        title = { Text("Offline Scam Scan Result") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(scanResultText!!)
                                TextButton(onClick = {
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, "InfiGuard Scam Safety Alert: Never share OTP, UPI PIN, or screen-share apps (AnyDesk/TeamViewer) with unknown callers. Report fraud at 1930.")
                                    }
                                    startActivity(Intent.createChooser(shareIntent, "Share Safety Alert"))
                                }) { Text("Share Safety Alert") }
                                if (!boostActive) PopupNativeAd()
                            }
                        },
                        confirmButton = {
                            Button(onClick = {
                                scanResultText = null
                                PolicySafeAdsManager.showInterstitialIfReady(this@MainActivity)
                            }) { Text("OK") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:1930")))
                            }) { Text("Dial 1930", color = MaterialTheme.colorScheme.error) }
                        }
                    )
                }

                Scaffold(
                    bottomBar = {
                        Column {
                            if (profileLoaded && isActivated) {
                            NavigationBar(containerColor = Color(0xFF0F172A)) {
                                NavigationBarItem(
                                    selected = selectedTab == 0,
                                    onClick = { selectedTab = 0 },
                                    icon = { Icon(Icons.Rounded.Search, contentDescription = "Search") },
                                    label = { Text("Search", maxLines = 1) }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 1,
                                    onClick = { selectedTab = 1 },
                                    icon = { Icon(Icons.Rounded.Call, contentDescription = "Call Log") },
                                    label = { Text("Calls", maxLines = 1) }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 2,
                                    onClick = { selectedTab = 2 },
                                    icon = { Icon(Icons.Rounded.Shield, contentDescription = "Shield") },
                                    label = { Text("Shield", maxLines = 1) }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 3,
                                    onClick = { selectedTab = 3 },
                                    icon = { Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Scanner") },
                                    label = { Text("Scanner", maxLines = 1) }
                                )
                                NavigationBarItem(
                                    selected = selectedTab == 4,
                                    onClick = { selectedTab = 4 },
                                    icon = { Icon(Icons.Rounded.Person, contentDescription = "Profile") },
                                    label = { Text("Profile", maxLines = 1) }
                                )
                            }
                            }
                            if (profileLoaded && isActivated && !boostActive) TestBannerAd()
                        }
                    }
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                        if (!profileLoaded) {
                            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                        } else {
                        if (!isActivated) {
                            RegistrationOnlyScreen(
                                sims = activeSims,
                                googleEmail = verifiedGoogleEmail,
                                statusBanner = statusBanner,
                                onSignInWithGoogle = {
                                    val hasPhonePerm = androidx.core.content.ContextCompat.checkSelfPermission(
                                        this@MainActivity, Manifest.permission.READ_PHONE_STATE
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (!hasPhonePerm) {
                                        showContactsDisclosure = true
                                    }
                                    googleSignInLauncher.launch(GoogleAccountHelper.createGoogleSignInIntent())
                                },
                                onBindVerifiedSim = { rawPhone, name, company, shareName, sim ->
                                    val gEmail = verifiedGoogleEmail
                                    if (gEmail.isNullOrBlank() && sim == null) {
                                        statusBanner = "Tap 'Auto-Detect Google & SIM' first."
                                        return@RegistrationOnlyScreen
                                    }
                                    val autoNumber = sim?.simNumberHint?.takeIf { it.isNotBlank() } ?: rawPhone
                                    val verifiedE164 = if (autoNumber.isNotBlank() && sim != null) {
                                        val matchRes = SimOtpVerifier.verifyStrictCarrierSimMatch(sim, autoNumber)
                                        if (matchRes is SimMatchResult.Verified) matchRes.e164 else SimOtpVerifier.normalizeInput(autoNumber)
                                    } else if (autoNumber.isNotBlank()) {
                                        SimOtpVerifier.normalizeInput(autoNumber)
                                    } else {
                                        "SIM-${sim?.subscriptionId ?: "GOOGLE"}"
                                    }
                                    BiometricLockHelper.authenticateForSimBind(
                                        activity = this@MainActivity,
                                        onFailure = { msg -> statusBanner = msg },
                                        onSuccess = {
                                            val nowSec = System.currentTimeMillis() / 1000L
                                            scope.launch {
                                                try {
                                                    val entity = withContext(Dispatchers.IO) {
                                                        LocalDb.init(applicationContext)
                                                        val pubHex = KeyManager.getPubKeyHex(applicationContext)
                                                        val priv = KeyManager.getPrivateKey(applicationContext)
                                                        val fp = sim?.let { SimBindingManager.computeSimFingerprint(it, verifiedE164, pubHex) }
                                                        val prof = LocalProfileEntity(
                                                            displayName = name.ifBlank { "InfiGuard User" },
                                                            phoneE164 = verifiedE164,
                                                            company = company.ifBlank { null },
                                                            jobTitle = null, email = null, googleEmail = gEmail, avatarLocalUri = null,
                                                            boundSubId = sim?.subscriptionId, boundSlotIndex = sim?.slotIndex,
                                                            simFingerprint = fp, isPhoneVerified = true, verifiedAt = nowSec,
                                                            shareNamePublicly = shareName, updatedAt = nowSec
                                                        )
                                                        LocalDb.saveProfile(prof)
                                                        if (shareName) {
                                                            val claim = ProfileNameSync.createNameBroadcast(
                                                                LocalUserProfile(prof.displayName, verifiedE164, verifiedEmail = "", company = company, shareNamePublicly = true),
                                                                seq = nowSec, timestampSec = nowSec, pubKeyHex = pubHex, privateKey32Bytes = priv
                                                            )
                                                            if (claim != null) {
                                                                val p20 = FastPrefixGate().prefix20(verifiedE164)
                                                                LocalDb.upsertSyncedCallerNameNow(claim, p20)
                                                                val json = JSONObject().apply {
                                                                    put("type", "name"); put("hash", claim.numberHash); put("p20", p20)
                                                                    put("name", claim.displayName); put("email", claim.verifiedEmail); put("seq", claim.seq)
                                                                    put("ts", claim.timestampSec); put("pk", claim.pubKeyHex)
                                                                    put("nonce", claim.powNonce); put("sig", claim.signatureHex)
                                                                }.toString()
                                                                LocalDb.enqueueOutboxJson(json, nowSec)
                                                            }
                                                        }
                                                        prof
                                                    }
                                                    savedProfile = entity
                                                    NostrRelayPool.subscribeIncomingBeacons(applicationContext)
                                                    NostrRelayPool.subscribeGuardianAlerts(applicationContext)
                                                    WorkManager.getInstance(this@MainActivity)
                                                        .enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
                                                    val trust = SimTenureTracker.computeTrustWeight(nowSec, nowSec)
                                                    statusBanner = "All Features Activated! (${gEmail ?: "SIM"} Bound, Trust ${"%.2f".format(trust)})"
                                                    selectedTab = 0
                                                } catch (t: Throwable) {
                                                    statusBanner = "Activation error: ${t.javaClass.simpleName}: ${t.message}"
                                                }
                                            }
                                        }
                                    )
                                }
                            )
                        } else {
                        when (selectedTab) {
                            0 -> SearchHomeTab(
                                isActivated = isActivated,
                                isGuardianPaired = pairedGuardian != null,
                                spamStats = spamStats,
                                onNavigateTab = { target -> selectedTab = target },
                                statusBanner = statusBanner,
                                boostActive = boostActive,
                                boostRemaining = boostRemaining,
                                onActivate24hBoost = {
                                    PolicySafeAdsManager.showRewardedForDeepSync(
                                        activity = this@MainActivity,
                                        onRewardEarned = {
                                            PolicySafeAdsManager.activate24HourBoost(applicationContext)
                                            boostActive = true
                                            boostRemaining = PolicySafeAdsManager.getBoostRemainingText(applicationContext)
                                            statusBanner = "24-Hour Ad-Free Boost unlocked! Syncing priority relay cache..."
                                            scope.launch(Dispatchers.IO) {
                                                NostrRelaySyncWorker.syncNow(applicationContext, forceFullSync = true)
                                            }
                                        },
                                        onAdDismissedWithoutReward = {
                                            statusBanner = "Watch the full Rewarded Ad to unlock 24h Ad-Free Boost."
                                        }
                                    )
                                },
                                onRewardedDeepSync = { query, onResults, onDone ->
                                    if (!isActivated) {
                                        onDone()
                                        selectedTab = 4
                                        statusBanner = "Please complete Google Login + Name + SIM Binding first."
                                        return@SearchHomeTab
                                    }
                                    val prefetchJob = scope.async(Dispatchers.IO) {
                                        val targetHash = if (query.count { it.isDigit() } >= 7) {
                                            NumberHasher.normalizeToE164(query)?.let { NumberHasher.hashE164(it) }
                                        } else null
                                        val synced = if (targetHash != null) {
                                            NostrRelaySyncWorker.fastSearch(applicationContext, targetHash)
                                        } else {
                                            NostrRelaySyncWorker.syncNow(applicationContext, forceFullSync = true)
                                        }
                                        synced to CallerSearchEngine.search(query, bypassHotCache = true)
                                    }
                                    if (PolicySafeAdsManager.isBoostActive(applicationContext)) {
                                        scope.launch {
                                            val (synced, results) = prefetchJob.await()
                                            onResults(results)
                                            deepSearchPopupResults = results
                                            onDone()
                                            statusBanner = "Ad-Free Boost Deep Search ($synced relay matches)."
                                        }
                                    } else {
                                        PolicySafeAdsManager.showRewardedForDeepSync(
                                            activity = this@MainActivity,
                                            onRewardEarned = {
                                                scope.launch {
                                                    val (synced, results) = prefetchJob.await()
                                                    onResults(results)
                                                    deepSearchPopupResults = results
                                                    onDone()
                                                    statusBanner = "Deep Search complete ($synced relay matches)."
                                                }
                                            },
                                            onAdDismissedWithoutReward = {
                                                prefetchJob.cancel()
                                                onDone()
                                                statusBanner = "Complete the ad to view Deep Search results."
                                            }
                                        )
                                    }
                                }
                            )
                            1 -> CallLogTab(
                                recentCalls = recentCalls,
                                seniorMode = seniorMode,
                                boostActive = boostActive,
                                onInspectCall = inspectUnknownNumberWithAd,
                                onUnblockWithAd = unblockWithRewardedAd,
                                onRequestCallLogPerm = { showContactsDisclosure = true },
                                onRefreshCalls = {
                                    scope.launch { recentCalls = CallLogSyncHelper.loadMergedCallLog(applicationContext) }
                                }
                            )
                            2 -> ShieldControlsTab(
                                hasTelephony = hasTelephony,
                                scamWaves = scamWaves,
                                onRequestCallScreening = { requestRole(RoleManager.ROLE_CALL_SCREENING) },
                                onRequestUssdGuard = { requestRole(RoleManager.ROLE_CALL_REDIRECTION) },
                                onRequestOverlay = {
                                    if (!Settings.canDrawOverlays(this@MainActivity)) {
                                        statusBanner = "If Android shows 'App was denied access', open Settings → Apps → InfiGuard → ⋮ (top-right) → Allow restricted settings, then enable Overlay."
                                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                                    } else {
                                        statusBanner = "Overlay permission is already active!"
                                    }
                                },
                                onRequestContacts = { showContactsDisclosure = true }
                            )
                            3 -> ScamScannerTab(
                                isActivated = isActivated,
                                onScanScreenshot = {
                                    if (!isActivated) { selectedTab = 4; statusBanner = "Activate profile first in Profile tab."; return@ScamScannerTab }
                                    imagePicker.launch("image/*")
                                }
                            )
                            4 -> ProfileAndSimTab(
                                sims = activeSims,
                                savedProfile = savedProfile,
                                seniorMode = seniorMode,
                                onToggleSeniorMode = { enabled ->
                                    seniorMode = enabled
                                    getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE)
                                        .edit().putBoolean("senior_mode", enabled).apply()
                                },
                                pairedGuardian = pairedGuardian,
                                onShowGuardianQr = { showGuardianQrDialog = true },
                                onScanGuardianQr = { showGuardianScanChooser = true },
                                onUnpairGuardian = {
                                    FamilyGuardianMesh.unpairGuardian(applicationContext)
                                    pairedGuardian = null
                                    statusBanner = "Family Guardian unpaired."
                                },
                                onExportBackup = { backupDialogMode = "export" },
                                onImportBackup = { backupDialogMode = "import" },
                                onOpenBlocklistManager = { showBlocklistManager = true },
                                onOpenVipNotesManager = { showVipNotesManager = true },
                                googleEmail = verifiedGoogleEmail,
                                onSignInWithGoogle = {
                                    val hasPhonePerm = androidx.core.content.ContextCompat.checkSelfPermission(
                                        this@MainActivity, Manifest.permission.READ_PHONE_STATE
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (!hasPhonePerm) {
                                        showContactsDisclosure = true
                                    }
                                    googleSignInLauncher.launch(GoogleAccountHelper.createGoogleSignInIntent())
                                },
                                statusBanner = statusBanner,
                                onBindVerifiedSim = { rawPhone, name, company, shareName, sim ->
                                    val gEmail = verifiedGoogleEmail
                                    if (gEmail.isNullOrBlank() && sim == null) {
                                        statusBanner = "Tap 'Auto-Detect Google & SIM' first."
                                        return@ProfileAndSimTab
                                    }
                                    val autoNumber = sim?.simNumberHint?.takeIf { it.isNotBlank() } ?: rawPhone
                                    val verifiedE164 = if (autoNumber.isNotBlank() && sim != null) {
                                        val matchRes = SimOtpVerifier.verifyStrictCarrierSimMatch(sim, autoNumber)
                                        if (matchRes is SimMatchResult.Verified) matchRes.e164 else SimOtpVerifier.normalizeInput(autoNumber)
                                    } else if (autoNumber.isNotBlank()) {
                                        SimOtpVerifier.normalizeInput(autoNumber)
                                    } else {
                                        "SIM-${sim?.subscriptionId ?: "GOOGLE"}"
                                    }
                                    BiometricLockHelper.authenticateForSimBind(
                                        activity = this@MainActivity,
                                        onFailure = { msg -> statusBanner = msg },
                                        onSuccess = {
                                            val nowSec = System.currentTimeMillis() / 1000L
                                            scope.launch {
                                                try {
                                                    val entity = withContext(Dispatchers.IO) {
                                                        LocalDb.init(applicationContext)
                                                        val pubHex = KeyManager.getPubKeyHex(applicationContext)
                                                        val priv = KeyManager.getPrivateKey(applicationContext)
                                                        val fp = sim?.let { SimBindingManager.computeSimFingerprint(it, verifiedE164, pubHex) }
                                                        val prof = LocalProfileEntity(
                                                            displayName = name.ifBlank { "InfiGuard User" },
                                                            phoneE164 = verifiedE164,
                                                            company = company.ifBlank { null },
                                                            jobTitle = null, email = null, googleEmail = gEmail, avatarLocalUri = null,
                                                            boundSubId = sim?.subscriptionId, boundSlotIndex = sim?.slotIndex,
                                                            simFingerprint = fp, isPhoneVerified = true, verifiedAt = nowSec,
                                                            shareNamePublicly = shareName, updatedAt = nowSec
                                                        )
                                                        LocalDb.saveProfile(prof)
                                                        if (shareName) {
                                                            val claim = ProfileNameSync.createNameBroadcast(
                                                                LocalUserProfile(prof.displayName, verifiedE164, verifiedEmail = "", company = company, shareNamePublicly = true),
                                                                seq = nowSec, timestampSec = nowSec, pubKeyHex = pubHex, privateKey32Bytes = priv
                                                            )
                                                            if (claim != null) {
                                                                val p20 = FastPrefixGate().prefix20(verifiedE164)
                                                                LocalDb.upsertSyncedCallerNameNow(claim, p20)
                                                                val json = JSONObject().apply {
                                                                    put("type", "name"); put("hash", claim.numberHash); put("p20", p20)
                                                                    put("name", claim.displayName); put("email", claim.verifiedEmail); put("seq", claim.seq)
                                                                    put("ts", claim.timestampSec); put("pk", claim.pubKeyHex)
                                                                    put("nonce", claim.powNonce); put("sig", claim.signatureHex)
                                                                }.toString()
                                                                LocalDb.enqueueOutboxJson(json, nowSec)
                                                            }
                                                        }
                                                        prof
                                                    }
                                                    savedProfile = entity
                                                    NostrRelayPool.subscribeIncomingBeacons(applicationContext)
                                                    NostrRelayPool.subscribeGuardianAlerts(applicationContext)
                                                    WorkManager.getInstance(this@MainActivity)
                                                        .enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
                                                    val trust = SimTenureTracker.computeTrustWeight(nowSec, nowSec)
                                                    statusBanner = "All Features Activated! (${gEmail ?: "SIM"} Bound, Trust ${"%.2f".format(trust)})"
                                                    selectedTab = 0
                                                } catch (t: Throwable) {
                                                    statusBanner = "Activation error: ${t.javaClass.simpleName}: ${t.message}"
                                                }
                                            }
                                        }
                                    )
                                },
                                onRewardedBookSync = { _ ->
                                    if (!isActivated) {
                                        statusBanner = "Please activate InfiGuard first."
                                    } else {
                                        val lastSyncMs = getSharedPreferences("infiguard_sync_prefs", Context.MODE_PRIVATE)
                                            .getLong("last_contact_sync_ms", 0L)
                                        val cooldownMs = 30L * 86_400_000L
                                        val elapsedMs = System.currentTimeMillis() - lastSyncMs
                                        if (lastSyncMs > 0L && elapsedMs < cooldownMs) {
                                            val daysLeft = ((cooldownMs - elapsedMs) / 86_400_000L).coerceAtLeast(1L)
                                            statusBanner = "Contacts & directory already synced recently."
                                        } else {
                                            showContactSyncConfirm = true
                                        }
                                    }
                                },
                                onDeleteMyData = {
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) {
                                                LocalDb.init(applicationContext)
                                                runCatching {
                                                    val prof = LocalDb.getProfile()
                                                    if (prof != null) {
                                                        val h = NumberHasher.hashE164(prof.phoneE164)
                                                        if (h != null) {
                                                            val nowSec = System.currentTimeMillis() / 1000L
                                                            val unlistPayload = JSONObject().apply {
                                                                put("type", "unlist")
                                                                put("hash", h)
                                                                put("ts", nowSec)
                                                            }.toString()
                                                            val signedUnlist = NostrEventSigner.wrapPayloadToNostrEvent(
                                                                applicationContext, unlistPayload, nowSec, tTag = "infiguard-v1", dTagOverride = h
                                                            )
                                                            NostrRelayPool.broadcastEvent(signedUnlist)
                                                        }
                                                    }
                                                }
                                                LocalDb.clearLocalProfileAndInvalidateSim()
                                                CallerSearchEngine.invalidateHotCache()
                                                IncomingBeaconCache.clear()
                                                FamilyGuardianMesh.wipeAll(applicationContext)
                                                pairedGuardian = null
                                                KeyManager.wipeIdentityKey(applicationContext)
                                                getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE).edit().clear().commit()
                                                getSharedPreferences("infiguard_sync_prefs", Context.MODE_PRIVATE).edit().clear().commit()
                                            }
                                            savedProfile = null
                                            verifiedGoogleEmail = null
                                            recentCalls = emptyList()
                                            boostActive = false
                                            boostRemaining = null
                                            seniorMode = false
                                            scamWaves = emptyList()
                                            spamStats = SpamStats(0, 0, 0)
                                            statusBanner = "All local profile data & SIM binding erased."
                                        } catch (t: Throwable) {
                                            statusBanner = "Delete error: ${t.javaClass.simpleName}: ${t.message}"
                                        }
                                    }
                                }
                            )
                        }
                        }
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
fun SearchHomeTab(
    isActivated: Boolean,
    isGuardianPaired: Boolean,
    spamStats: SpamStats,
    onNavigateTab: (Int) -> Unit,
    statusBanner: String?,
    boostActive: Boolean,
    boostRemaining: String?,
    onActivate24hBoost: () -> Unit,
    onRewardedDeepSync: (String, (List<CallerSearchResult>) -> Unit, () -> Unit) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var isSearching by remember { mutableStateOf(false) }
    LaunchedEffect(searchQuery) {
        if (searchQuery.count { it.isDigit() } >= 7) {
            NostrRelayPool.warmUp()
            if (searchQuery.count { it.isDigit() } >= 10) {
                withContext(Dispatchers.Default) {
                    NumberHasher.normalizeToE164(searchQuery)?.let { NumberHasher.hashE164(it) }
                }
            }
        }
    }
    val cachedContactsCount by ContactAllowlistCache.cachedCount.collectAsState()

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
                Text(if (isActivated) "InfiGuard Active" else "Activation Required (Open Profile)", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                Text(
                    "Zero-Server • Encrypted • $cachedContactsCount Contacts Cached",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFE0F2FE)
                )
            }
        }

        if (statusBanner != null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A5F)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Text(statusBanner, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBAE6FD))
            }
        }

        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Caller & Number Deep Search", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Enter +91 number or name...") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        if (searchQuery.isNotBlank() && !isSearching) {
                            isSearching = true
                            onRewardedDeepSync(searchQuery, { }, { isSearching = false })
                        }
                    },
                    enabled = searchQuery.isNotBlank() && !isSearching,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isSearching) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                        Spacer(Modifier.width(8.dp))
                        Text("Searching Directory...")
                    } else {
                        Icon(Icons.Rounded.Search, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Deep Search")
                    }
                }
            }
        }

        val ctxBoost = LocalContext.current
        val showBoostCard = remember(boostActive) { boostActive || PolicySafeAdsManager.isBoostAvailable(ctxBoost) }
        if (showBoostCard) {
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = if (boostActive) Color(0xFF064E3B) else MaterialTheme.colorScheme.surface)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        if (boostActive) "24-Hour Ad-Free Boost Active" else "24-Hour Ad-Free Boost",
                        fontWeight = FontWeight.Bold,
                        color = if (boostActive) Color(0xFFA7F3D0) else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        if (boostActive) "${boostRemaining ?: "Active"} • Ad-free Deep Search & priority cache"
                        else "Watch 1 Rewarded Ad for 24h ad-free Deep Searches",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (boostActive) Color(0xFFD1FAE5) else Color(0xFF94A3B8)
                    )
                }
                if (!boostActive) {
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onActivate24hBoost) { Text("Unlock") }
                }
            }
        }
        }

        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Row(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${spamStats.screenedCount}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("Screened", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${spamStats.blockedCount}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color(0xFFEF4444))
                    Text("Blocked", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("${spamStats.scansCount}", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color(0xFF34D399))
                    Text("Scam Scans", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                }
            }
        }

        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Live Protection Summary", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                val ctxHome = LocalContext.current
                val hasOverlay = Settings.canDrawOverlays(ctxHome)
                val hasCallShield = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching { ctxHome.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING) }.getOrDefault(false)
                } else true
                val quietOn = QuietHoursHelper.isEnabled(ctxHome)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f).clickable { onNavigateTab(2) }) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Call Shield", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                            Text(if (hasCallShield) "Active" else "Setup Needed", fontWeight = FontWeight.Bold, color = if (hasCallShield) Color(0xFF34D399) else Color(0xFFFBBF24))
                        }
                    }
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f).clickable { onNavigateTab(2) }) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Call Overlay", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                            Text(if (hasOverlay) "Active" else "Setup Needed", fontWeight = FontWeight.Bold, color = if (hasOverlay) Color(0xFF34D399) else Color(0xFFFBBF24))
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f).clickable { onNavigateTab(2) }) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Quiet Hours", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                            Text(if (quietOn) "10 PM – 7 AM" else "Off", fontWeight = FontWeight.Bold, color = if (quietOn) Color(0xFF38BDF8) else Color(0xFF94A3B8))
                        }
                    }
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.weight(1f).clickable { onNavigateTab(4) }) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("Family Guardian", style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                            Text(if (isGuardianPaired) "Paired (E2EE)" else "Not Paired", fontWeight = FontWeight.Bold, color = if (isGuardianPaired) Color(0xFF34D399) else Color(0xFF94A3B8))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ShieldControlsTab(
    hasTelephony: Boolean,
    scamWaves: List<ScamCategoryStat>,
    onRequestCallScreening: () -> Unit,
    onRequestUssdGuard: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestContacts: () -> Unit
) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("infiguard_prefs", Context.MODE_PRIVATE) }
    var subTab by remember { mutableIntStateOf(0) } // 0=Protection, 1=Scam Waves
    var strictMode by remember { mutableStateOf(prefs.getBoolean("strict_mode", false)) }
    var quietHours by remember { mutableStateOf(QuietHoursHelper.isEnabled(ctx)) }
    var sim2Strict by remember { mutableStateOf(prefs.getBoolean("strict_sim2_only", false)) }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab, containerColor = Color(0xFF0F172A)) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("Protection") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Scam Waves") })
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (subTab == 0) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Strict Spam Block", fontWeight = FontWeight.SemiBold)
                            Text("Auto-block suspected spam & fake 1600 bank calls", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        }
                        Switch(checked = strictMode, onCheckedChange = {
                            strictMode = it
                            prefs.edit().putBoolean("strict_mode", it).apply()
                        })
                    }
                }

                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Quiet Hours (10 PM – 7 AM)", fontWeight = FontWeight.SemiBold)
                            Text("Silence unknown callers at night; VIPs & Contacts ring", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        }
                        Switch(checked = quietHours, onCheckedChange = {
                            quietHours = it
                            QuietHoursHelper.setEnabled(ctx, it)
                        })
                    }
                }

                if (hasTelephony) {
                    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(modifier = Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Per-SIM Strict Mode (SIM 2)", fontWeight = FontWeight.SemiBold)
                                Text("Apply strict blocking to SIM 2 while keeping SIM 1 relaxed", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                            }
                            Switch(checked = sim2Strict, onCheckedChange = {
                                sim2Strict = it
                                prefs.edit().putBoolean("strict_sim2_only", it).apply()
                            })
                        }
                    }

                    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Protection Permissions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            val hasOverlay = Settings.canDrawOverlays(ctx)
                            val hasContactsPerm = androidx.core.content.ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
                            val hasCallShield = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                runCatching { ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING) }.getOrDefault(false)
                            } else true
                            val hasUssdRole = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                runCatching { ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION) }.getOrDefault(false)
                            } else true

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = onRequestCallScreening, modifier = Modifier.weight(1f)) {
                                    Text(if (hasCallShield) "✓ Call Shield" else "Call Shield", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(onClick = onRequestOverlay, modifier = Modifier.weight(1f)) {
                                    Text(if (hasOverlay) "✓ Overlay" else "Overlay", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onRequestUssdGuard, modifier = Modifier.weight(1f)) {
                                    Text(if (hasUssdRole) "✓ USSD Guard" else "USSD Guard", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                OutlinedButton(onClick = onRequestContacts, modifier = Modifier.weight(1f)) {
                                    Text(if (hasContactsPerm) "✓ Contacts" else "Contacts", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            } else {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Regional Scam Waves", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, "InfiGuard Scam Alert: Watch out for fake KYC, Digital Arrest, and UPI refund QR scams. Never share OTP or screen-share. Dial 1930 for cyber fraud.")
                                }
                                ctx.startActivity(Intent.createChooser(shareIntent, "Share Safety Card"))
                            }) { Text("Share Alert") }
                        }
                        if (scamWaves.isEmpty()) {
                            Text("No active peer spam waves synced yet.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        } else {
                            scamWaves.forEach { wave ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(wave.category.replaceFirstChar { it.uppercase() }, fontWeight = FontWeight.Medium)
                                    Text("${wave.count} reports", style = MaterialTheme.typography.bodySmall, color = Color(0xFFFBBF24))
                                }
                            }
                        }
                    }
                }

                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Scam Awareness Quick Check", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        var quizAnswer by remember { mutableStateOf<String?>(null) }
                        Text("Someone sends a ₹5,000 UPI QR saying 'Scan and enter PIN to receive refund'. What should you do?", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { quizAnswer = "Incorrect: Entering a UPI PIN ALWAYS sends money out—never receives refunds." }, modifier = Modifier.weight(1f)) {
                                Text("Enter PIN", maxLines = 1)
                            }
                            Button(onClick = { quizAnswer = "Correct! Never enter a UPI PIN to receive money or refunds." }, modifier = Modifier.weight(1f)) {
                                Text("Reject & Report", maxLines = 1)
                            }
                        }
                        if (quizAnswer != null) {
                            Text(
                                quizAnswer!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (quizAnswer!!.startsWith("Correct")) Color(0xFF34D399) else Color(0xFFEF4444),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Protected Official Services", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Government, Emergency (112, 100, 108, 1930), UIDAI (1947), Railways (139), UPI (14440), Official 1600 Banking & 1800 Toll-Free numbers are permanently protected and can never be flagged.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ScamScannerTab(isActivated: Boolean, onScanScreenshot: () -> Unit) {
    var subTab by remember { mutableIntStateOf(0) } // 0=QR/Screenshot, 1=Link & 1930
    var urlInput by remember { mutableStateOf("") }
    var urlResult by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val ctxScan = LocalContext.current

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab, containerColor = Color(0xFF0F172A)) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("Screenshot & QR") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Link & 1930") })
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (subTab == 0) {
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Offline Screenshot & UPI QR Scanner", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("100% on-device ML Kit OCR, UPI VPA verifier & multi-language scam script detector.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        Button(onClick = onScanScreenshot, modifier = Modifier.fillMaxWidth()) {
                            Text(if (isActivated) "Choose Screenshot / QR" else "Activate Profile First")
                        }
                    }
                }
                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Common Scam Red Flags", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text("• UPI PIN only debits money—never needed to receive refunds.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        Text("• Police, CBI, or RBI never conduct 'Digital Arrests' on video calls.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        Text("• Never install AnyDesk or TeamViewer for bank KYC updates.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                    }
                }
            } else {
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
                                        LocalDb.incrementScanCounter(ctxScan)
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

                Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFF3B1219))) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Cyber Fraud Emergency", fontWeight = FontWeight.Bold, color = Color(0xFFFCA5A5))
                            Text("Dial 1930 immediately if you shared OTP or lost money.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFFECACA))
                        }
                        Button(
                            onClick = { ctxScan.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:1930"))) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                        ) { Text("Call 1930") }
                    }
                }
            }
        }
    }
}

@Composable
fun ProfileAndSimTab(
    sims: List<SimSlotOption>,
    savedProfile: LocalProfileEntity?,
    seniorMode: Boolean,
    onToggleSeniorMode: (Boolean) -> Unit,
    pairedGuardian: PairedGuardian?,
    onShowGuardianQr: () -> Unit,
    onScanGuardianQr: () -> Unit,
    onUnpairGuardian: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: () -> Unit,
    onOpenBlocklistManager: () -> Unit,
    onOpenVipNotesManager: () -> Unit,
    googleEmail: String?,
    onSignInWithGoogle: () -> Unit,
    statusBanner: String?,
    onBindVerifiedSim: (String, String, String, Boolean, SimSlotOption?) -> Unit,
    onRewardedBookSync: (Boolean) -> Unit,
    onDeleteMyData: () -> Unit
) {
    var subTab by remember { mutableIntStateOf(0) } // 0=Account, 1=Family QR, 2=Vault & Data
    var displayName by remember { mutableStateOf(savedProfile?.displayName ?: "") }
    var phoneNumber by remember { mutableStateOf(savedProfile?.phoneE164 ?: "") }
    var selectedSimIdx by remember { mutableIntStateOf(0) }

    LaunchedEffect(sims, selectedSimIdx) {
        val detected = sims.getOrNull(selectedSimIdx)?.simNumberHint
        if (!detected.isNullOrBlank() && phoneNumber.isBlank()) {
            phoneNumber = SimOtpVerifier.normalizeInput(detected)
        }
    }
    LaunchedEffect(googleEmail) {
        if (!googleEmail.isNullOrBlank() && displayName.isBlank()) {
            displayName = googleEmail.substringBefore("@").replaceFirstChar { it.uppercase() }
        }
    }
    var companyLocalOnly by remember { mutableStateOf(savedProfile?.company ?: "") }
    var shareName by remember { mutableStateOf(savedProfile?.shareNamePublicly ?: true) }
    var contributeContacts by remember { mutableStateOf(false) }
    val ctxProfile = LocalContext.current
    val guardianId = remember(savedProfile) { KeyManager.getPubKeyHex(ctxProfile).take(16).uppercase() }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab, containerColor = Color(0xFF0F172A)) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("Account") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Family QR") })
            Tab(selected = subTab == 2, onClick = { subTab = 2 }, text = { Text("Vault & Data") })
        }

        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (statusBanner != null) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A5F)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(statusBanner, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBAE6FD))
                }
            }

            if (subTab == 0) {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF064E3B)), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("InfiGuard Profile Active", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color(0xFFA7F3D0))
                        Text("Name: ${savedProfile?.displayName ?: displayName}", style = MaterialTheme.typography.bodyMedium, color = Color.White)
                        Text("Phone: ${savedProfile?.phoneE164 ?: phoneNumber}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD1FAE5))
                        if (!savedProfile?.googleEmail.isNullOrBlank()) {
                            Text("Google: ${savedProfile?.googleEmail}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD1FAE5))
                        }
                        if (!savedProfile?.company.isNullOrBlank()) {
                            Text("Company: ${savedProfile?.company}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFD1FAE5))
                        }
                    }
                }

                val lastContactSyncMs = ctxProfile.getSharedPreferences("infiguard_sync_prefs", Context.MODE_PRIVATE)
                    .getLong("last_contact_sync_ms", 0L)
                val syncElapsedMs = System.currentTimeMillis() - lastContactSyncMs
                val monthlyCooldownMs = 30L * 86_400_000L
                val daysUntilNextSync = if (lastContactSyncMs > 0L && syncElapsedMs < monthlyCooldownMs) {
                    ((monthlyCooldownMs - syncElapsedMs) / 86_400_000L).coerceAtLeast(1L)
                } else 0L

                if (daysUntilNextSync <= 0L) {
                    Button(
                        onClick = { onRewardedBookSync(true) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary)
                    ) {
                        Text("Sync Contacts & Directory")
                    }
                }
                Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        var relayStatus by remember { mutableStateOf("4 Public Relays Ready (0-RTT Pool)") }
                        Text("Decentralized Relay Health", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        Text(relayStatus, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        OutlinedButton(
                            onClick = {
                                NostrRelayPool.warmUp()
                                NostrRelayPool.subscribeIncomingBeacons(ctxProfile.applicationContext)
                                NostrRelayPool.subscribeGuardianAlerts(ctxProfile.applicationContext)
                                relayStatus = "Relays & real-time listeners pre-warmed (4 relays)"
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Warm Up Relays") }
                    }
                }
            } else if (subTab == 1) {
                Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Family Guardian Mesh (E2EE)", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        Text("My Key ID: $guardianId", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                        if (pairedGuardian != null) {
                            Text(
                                "Paired to: ${pairedGuardian.name} (${pairedGuardian.id})",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF34D399),
                                fontWeight = FontWeight.SemiBold
                            )
                        } else {
                            Text(
                                "Scan a family member's QR to send automatic E2EE alerts when high-risk scam calls are blocked.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF94A3B8)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onShowGuardianQr, modifier = Modifier.weight(1f)) { Text("Show QR") }
                            Button(onClick = onScanGuardianQr, modifier = Modifier.weight(1f)) { Text("Scan QR") }
                        }
                        if (pairedGuardian != null) {
                            TextButton(onClick = onUnpairGuardian) {
                                Text("Unpair Guardian", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            } else {
                Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Senior Shield Mode (Large Text)", fontWeight = FontWeight.SemiBold)
                            Text("Enlarges caller names and call pop-ups for easy reading", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        }
                        Switch(checked = seniorMode, onCheckedChange = onToggleSeniorMode)
                    }
                }

                Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Encrypted Vault & Lists", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        val scopeVault = rememberCoroutineScope()
                        var vaultKb by remember { mutableStateOf(LocalDb.getVaultSizeKb(ctxProfile)) }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Vault Size: ${vaultKb} KB", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                            OutlinedButton(
                                onClick = {
                                    scopeVault.launch(Dispatchers.IO) {
                                        LocalDb.pruneExpiredCache()
                                        vaultKb = LocalDb.getVaultSizeKb(ctxProfile)
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                            ) { Text("Compress & Prune", maxLines = 1) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onExportBackup, modifier = Modifier.weight(1f)) { Text("Export") }
                            OutlinedButton(onClick = onImportBackup, modifier = Modifier.weight(1f)) { Text("Import") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onOpenBlocklistManager, modifier = Modifier.weight(1f)) { Text("Blocklist") }
                            OutlinedButton(onClick = onOpenVipNotesManager, modifier = Modifier.weight(1f)) { Text("VIP & Notes") }
                        }
                    }
                }

                OutlinedButton(onClick = onDeleteMyData, modifier = Modifier.fillMaxWidth()) {
                    Text("Delete All Local Data & Unlist", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
fun CallLogItemCard(call: CallHistoryEntity, isLocallyBlocked: Boolean = false, onInspectCall: (String) -> Unit, onDialNumber: (String) -> Unit = {}, onToggleBlock: (String, Boolean) -> Unit = { _, _ -> }, seniorMode: Boolean = false, boostActive: Boolean = false) {
    val isUnknown = call.displayName.contains("Unknown", ignoreCase = true)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().clickable { onInspectCall(call.phoneE164) }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val (badgeLabel, badgeColor) = remember(call.displayName, call.verdict, call.reason) {
                when {
                    call.verdict == "AUTO_BLOCK" || call.verdict == "BLOCKED" || call.verdict == "WARN" -> "SPAM / RISK" to Color(0xFFEF4444)
                    call.displayName.contains("1600") || call.displayName.contains("Official", ignoreCase = true) || call.displayName.contains("Emergency", ignoreCase = true) -> "OFFICIAL" to Color(0xFF10B981)
                    call.displayName.contains("VIP", ignoreCase = true) -> "VIP ALLOW" to Color(0xFF38BDF8)
                    call.displayName.contains("Delivery", ignoreCase = true) -> "DELIVERY" to Color(0xFFF59E0B)
                    !isUnknown -> "VERIFIED" to Color(0xFF22C55E)
                    else -> "UNKNOWN" to Color(0xFF64748B)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        call.displayName,
                        style = if (seniorMode) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Surface(color = badgeColor.copy(alpha = 0.2f), shape = RoundedCornerShape(6.dp)) {
                        Text(badgeLabel, maxLines = 1, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, color = badgeColor, fontWeight = FontWeight.Bold)
                    }
                }
                val formattedTime = remember(call.timestampSec) {
                    java.text.SimpleDateFormat("dd MMM, hh:mm a", java.util.Locale.getDefault())
                        .format(java.util.Date(call.timestampSec * 1000L))
                }
                Text("${call.phoneE164} • ${call.verdict} • $formattedTime", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                Text(
                    if (boostActive) "Tap to Find Info (Ad-Free Boost)" else if (isUnknown) "Tap to Find Info (Watch Ad)" else "Tap to Refresh Info (Watch Ad)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onDialNumber(call.phoneE164) }) {
                    Icon(Icons.Rounded.Call, contentDescription = "Dial", tint = Color(0xFF10B981))
                }
                if (isLocallyBlocked) {
                    TextButton(onClick = { onToggleBlock(call.phoneE164, false) }) {
                        Text(if (boostActive) "Unblock" else "Unblock (Ad)", maxLines = 1)
                    }
                } else {
                    IconButton(onClick = { onToggleBlock(call.phoneE164, true) }) {
                        Icon(Icons.Rounded.Block, contentDescription = "Block", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
fun CallLogTab(
    recentCalls: List<CallHistoryEntity>,
    seniorMode: Boolean,
    boostActive: Boolean = false,
    onInspectCall: (String) -> Unit,
    onUnblockWithAd: (String, () -> Unit) -> Unit,
    onRequestCallLogPerm: () -> Unit,
    onRefreshCalls: () -> Unit
) {
    val ctx = LocalContext.current
    val hasCallLogPerm = androidx.core.content.ContextCompat.checkSelfPermission(
        ctx, Manifest.permission.READ_CALL_LOG
    ) == PackageManager.PERMISSION_GRANTED
    val scopeLog = rememberCoroutineScope()
    var subTab by remember { mutableIntStateOf(0) } // 0=Call Log, 1=Dialer
    var dialInput by remember { mutableStateOf("") }
    var filterMode by remember { mutableIntStateOf(0) } // 0=All, 1=Unknown, 2=Spam, 3=Blocked
    var blockedNumbers by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(recentCalls, filterMode, subTab) {
        blockedNumbers = withContext(Dispatchers.IO) { LocalDb.getBlockedNumbers() }
    }

    val filtered = remember(recentCalls, filterMode) {
        when (filterMode) {
            1 -> recentCalls.filter { it.displayName.contains("Unknown", ignoreCase = true) }
            2 -> recentCalls.filter { it.verdict == "AUTO_BLOCK" || it.verdict == "WARN" || it.verdict == "BLOCKED" }
            else -> recentCalls
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = subTab, containerColor = Color(0xFF0F172A)) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("Call Log") })
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Dialer") })
        }

        if (subTab == 0) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Call Log & Screened Calls",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = onRefreshCalls,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Refresh", maxLines = 1)
                    }
                }
                Text("Tap any unknown number to inspect caller details, or tap Dial to open in the InfiGuard Dialer.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(selected = filterMode == 0, onClick = { filterMode = 0 }, label = { Text("All (${recentCalls.size})") })
                    FilterChip(selected = filterMode == 1, onClick = { filterMode = 1 }, label = { Text("Unknown") })
                    FilterChip(selected = filterMode == 2, onClick = { filterMode = 2 }, label = { Text("Spam") })
                    FilterChip(selected = filterMode == 3, onClick = { filterMode = 3 }, label = { Text("Blocked (${blockedNumbers.size})") })
                }
                if (!hasCallLogPerm) {
                    Button(onClick = onRequestCallLogPerm, modifier = Modifier.fillMaxWidth()) {
                        Text("Allow Phone Call Log Access")
                    }
                }
                if (filterMode == 3) {
                    if (blockedNumbers.isEmpty()) {
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                            Text("No blocked numbers yet.", modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                        }
                    } else {
                        blockedNumbers.forEach { num ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth().clickable { onInspectCall(num) }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(num, style = if (seniorMode) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                                        Text("Blocked Locally • Tap to inspect", style = MaterialTheme.typography.bodySmall, color = Color(0xFFEF4444))
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            onUnblockWithAd(num) {
                                                scopeLog.launch(Dispatchers.IO) {
                                                    blockedNumbers = LocalDb.getBlockedNumbers()
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) { Text(if (boostActive) "Unblock" else "Unblock (Ad)", maxLines = 1) }
                                }
                            }
                        }
                    }
                } else if (filtered.isEmpty()) {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Text("No matching calls logged yet. Allow Phone Call Log Access above or enable Call Shield on the Shield tab.", modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                    }
                } else {
                    filtered.forEach { call ->
                        val isBlockedNow = blockedNumbers.contains(call.phoneE164) ||
                            FastNumberIndex.contains(LocalDb.localBlockIndex, FastNumberIndex.packE164ToLong(call.phoneE164))
                        CallLogItemCard(
                            call = call,
                            isLocallyBlocked = isBlockedNow,
                            onInspectCall = onInspectCall,
                            onDialNumber = { num ->
                                dialInput = num
                                subTab = 1
                            },
                            onToggleBlock = { num, shouldBlock ->
                                if (shouldBlock) {
                                    scopeLog.launch(Dispatchers.IO) {
                                        LocalDb.addLocalBlockAsync(num)
                                        kotlinx.coroutines.delay(120L)
                                        blockedNumbers = LocalDb.getBlockedNumbers()
                                    }
                                } else {
                                    onUnblockWithAd(num) {
                                        scopeLog.launch(Dispatchers.IO) {
                                            blockedNumbers = LocalDb.getBlockedNumbers()
                                        }
                                    }
                                }
                            },
                            seniorMode = seniorMode,
                            boostActive = boostActive
                        )
                    }
                }
            }
        } else {
            InfiGuardDialerView(
                dialInput = dialInput,
                onDialInputChange = { dialInput = it },
                onDeepInspect = onInspectCall,
                seniorMode = seniorMode
            )
        }
    }
}

@Composable
fun InfiGuardDialerView(
    dialInput: String,
    onDialInputChange: (String) -> Unit,
    onDeepInspect: (String) -> Unit,
    seniorMode: Boolean
) {
    val ctx = LocalContext.current
    var liveMatch by remember { mutableStateOf<CallerSearchResult?>(null) }

    LaunchedEffect(dialInput) {
        if (dialInput.count { it.isDigit() } >= 3) {
            liveMatch = withContext(Dispatchers.IO) {
                CallerSearchEngine.search(dialInput).firstOrNull()
            }
        } else {
            liveMatch = null
        }
    }

    val normalizedDial = remember(dialInput) {
        NumberHasher.normalizeToE164(dialInput) ?: dialInput.trim()
    }
    val circleHint = remember(normalizedDial) {
        if (normalizedDial.count { it.isDigit() } >= 3) TelecomCircleLookup.lookup(normalizedDial) else ""
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = dialInput.ifBlank { "Enter number..." },
                        style = if (seniorMode) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (dialInput.isBlank()) Color(0xFF64748B) else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (dialInput.isNotEmpty()) {
                        IconButton(onClick = { onDialInputChange(dialInput.dropLast(1)) }) {
                            Icon(Icons.Rounded.Backspace, contentDescription = "Backspace")
                        }
                    }
                }
                if (normalizedDial.isNotBlank() && normalizedDial != dialInput) {
                    Text("Auto-Formatted: $normalizedDial", style = MaterialTheme.typography.labelSmall, color = Color(0xFF38BDF8))
                }
                if (liveMatch != null) {
                    val isRisk = liveMatch!!.statusLabel.contains("Spam", ignoreCase = true) || liveMatch!!.statusLabel.contains("Blocked", ignoreCase = true)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${liveMatch!!.matchedName} • ${liveMatch!!.statusLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isRisk) Color(0xFFEF4444) else Color(0xFF34D399),
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (liveMatch!!.matchedName == "Unknown Number" && normalizedDial.count { it.isDigit() } >= 10) {
                            TextButton(onClick = { onDeepInspect(normalizedDial) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                Text("Deep Check", maxLines = 1)
                            }
                        }
                    }
                } else if (circleHint.isNotBlank()) {
                    Text(circleHint, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                }
            }
        }

        // Quick Emergency & Helpline Speed-Dial Chips
        Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("112" to "112 SOS", "1930" to "1930 Cyber", "139" to "139 Rail", "1947" to "1947 UIDAI").forEach { (num, label) ->
                AssistChip(onClick = { onDialInputChange(num) }, label = { Text(label) })
            }
        }

        // Full 4x3 Keypad
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf("*", "0", "#")
        )
        rows.forEach { row ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { key ->
                    FilledTonalButton(
                        onClick = { onDialInputChange(dialInput + key) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).height(54.dp)
                    ) {
                        Text(key, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(
                onClick = { if (!dialInput.startsWith("+")) onDialInputChange("+$dialInput") },
                modifier = Modifier.weight(1f).height(50.dp)
            ) { Text("+", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }

            var pendingRiskyDial by remember { mutableStateOf<String?>(null) }
            if (pendingRiskyDial != null) {
                AlertDialog(
                    onDismissRequest = { pendingRiskyDial = null },
                    title = { Text("Spam / Scam Warning") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${pendingRiskyDial!!} is flagged (${liveMatch?.statusLabel ?: "Spam Risk"}). Are you sure you want to call?")
                            if (!PolicySafeAdsManager.isBoostActive(ctx)) PopupNativeAd()
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                val target = pendingRiskyDial!!
                                pendingRiskyDial = null
                                CallSessionTracker.lastNumberE164 = target
                                CallSessionTracker.lastResolvedName = liveMatch?.matchedName
                                CallSessionTracker.lastVerdict = CallVerdict.WARN
                                ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$target")))
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
                        ) { Text("Call Anyway") }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingRiskyDial = null }) { Text("Cancel") }
                    }
                )
            }

            Button(
                onClick = {
                    val raw = dialInput.trim()
                    val ussdForwarding = Regex("^(\\*\\*?21\\*|\\*401\\*|\\*\\*67\\*|\\*\\*61\\*|\\*\\*62\\*).+#?$")
                    if (ussdForwarding.matches(raw)) {
                        onDialInputChange("")
                        return@Button
                    }
                    if (normalizedDial.isNotBlank()) {
                        val isRisk = liveMatch?.statusLabel?.contains("Spam", ignoreCase = true) == true ||
                            liveMatch?.statusLabel?.contains("Blocked", ignoreCase = true) == true
                        if (isRisk) {
                            pendingRiskyDial = normalizedDial
                        } else {
                            CallSessionTracker.lastNumberE164 = normalizedDial
                            CallSessionTracker.lastResolvedName = liveMatch?.matchedName
                            CallSessionTracker.lastVerdict = CallVerdict.ALLOW
                            ctx.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$normalizedDial")))
                        }
                    }
                },
                enabled = dialInput.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                modifier = Modifier.weight(2f).height(50.dp)
            ) {
                Icon(Icons.Rounded.Call, contentDescription = "Call")
                Spacer(Modifier.width(8.dp))
                Text("Call", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = { onDialInputChange("") },
                modifier = Modifier.weight(1f).height(50.dp)
            ) { Text("Clear", maxLines = 1) }
        }
    }
}

@Composable
fun RegistrationOnlyScreen(
    sims: List<SimSlotOption>,
    googleEmail: String?,
    statusBanner: String?,
    onSignInWithGoogle: () -> Unit,
    onBindVerifiedSim: (String, String, String, Boolean, SimSlotOption?) -> Unit
) {
    var displayName by remember { mutableStateOf("") }
    var phoneNumber by remember { mutableStateOf("") }
    var selectedSimIdx by remember { mutableIntStateOf(0) }
    var companyLocalOnly by remember { mutableStateOf("") }
    var shareName by remember { mutableStateOf(true) }

    LaunchedEffect(sims, selectedSimIdx) {
        val detected = sims.getOrNull(selectedSimIdx)?.simNumberHint
        if (!detected.isNullOrBlank()) {
            phoneNumber = SimOtpVerifier.normalizeInput(detected)
        }
    }
    LaunchedEffect(googleEmail) {
        if (!googleEmail.isNullOrBlank() && displayName.isBlank()) {
            displayName = googleEmail.substringBefore("@").replaceFirstChar { it.uppercase() }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(listOf(Color(0xFF1D4ED8), Color(0xFF0EA5E9))),
                    shape = RoundedCornerShape(18.dp)
                )
                .padding(18.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Welcome to InfiGuard", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
                Text("Verify your Google account or SIM to activate zero-server protection.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFE0F2FE))
            }
        }

        if (statusBanner != null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A5F)), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Text(statusBanner, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBAE6FD))
            }
        }

        // Area 1: Auto-Detect Google & SIM
        OutlinedButton(onClick = onSignInWithGoogle, modifier = Modifier.fillMaxWidth()) {
            Text(if (googleEmail != null) "Google Detected: $googleEmail" else "Auto-Detect Google & SIM")
        }

        if (sims.isNotEmpty()) {
            Text("Select SIM:", style = MaterialTheme.typography.labelLarge)
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                sims.forEachIndexed { idx, sim ->
                    FilterChip(selected = selectedSimIdx == idx, onClick = { selectedSimIdx = idx }, label = { Text(sim.carrierLabel) })
                }
            }
        }

        OutlinedTextField(value = displayName, onValueChange = { displayName = it }, label = { Text("Public Display Name") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = phoneNumber.ifBlank { "Auto-detected from SIM" },
            onValueChange = {},
            readOnly = true,
            enabled = false,
            label = { Text("Phone (Auto-Detected & Locked)") },
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(value = companyLocalOnly, onValueChange = { companyLocalOnly = it }, label = { Text("Company / Bio (Local Only)") }, modifier = Modifier.fillMaxWidth())

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = shareName, onCheckedChange = { shareName = it })
            Text("Sync my display name to caller directory", style = MaterialTheme.typography.bodySmall)
        }

        Button(
            onClick = { onBindVerifiedSim(phoneNumber, displayName, companyLocalOnly, shareName, sims.getOrNull(selectedSimIdx)) },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Activate InfiGuard") }

        Card(shape = RoundedCornerShape(12.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Zero-Server Privacy Guarantee", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(
                    "Your data is encrypted locally with Android Keystore + SQLCipher. Government, 1600 Banking, and Emergency numbers are never flagged.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF94A3B8)
                )
            }
        }
    }
}
