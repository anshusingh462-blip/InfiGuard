package com.infiguard.app

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import com.infiguard.app.data.LocalDb
import com.infiguard.app.profile.SimBindingManager
import com.infiguard.app.profile.SimOtpVerifier
import com.infiguard.app.profile.SimSlotOption
import com.infiguard.app.sync.NostrRelaySyncWorker
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val roleLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PolicySafeAdsManager.preloadInterstitial(applicationContext)
        PolicySafeAdsManager.preloadRewarded(applicationContext)

        val hasTelephony = packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)

        setContent {
            MaterialTheme {
                var showContactsDisclosure by remember { mutableStateOf(false) }
                val scope = rememberCoroutineScope()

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

                Scaffold(bottomBar = { TestBannerAd() }) { innerPadding ->
                    BoxWithConstraints(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                        val isExpanded = maxWidth >= 600.dp // Tablet mode
                        InfiGuardAdaptiveScreen(
                            isExpanded = isExpanded,
                            hasTelephony = hasTelephony,
                            sims = if (hasTelephony) SimBindingManager.getActiveSims(this@MainActivity) else emptyList(),
                            onRequestCallScreening = { requestRole(RoleManager.ROLE_CALL_SCREENING) },
                            onRequestUssdGuard = { requestRole(RoleManager.ROLE_CALL_REDIRECTION) },
                            onRequestOverlay = {
                                if (!Settings.canDrawOverlays(this@MainActivity)) {
                                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                                }
                            },
                            onRequestContacts = { showContactsDisclosure = true },
                            onVerifySimOtp = { e164 ->
                                val challenge = SimOtpVerifier.createChallenge(
                                    e164, KeyManager.getPubKeyHex(this@MainActivity), System.currentTimeMillis() / 1000L
                                )
                                SimOtpVerifier.launchLoopbackSmsIntent(this@MainActivity, challenge)
                            },
                            onRewardedDeepSync = {
                                PolicySafeAdsManager.showRewardedForDeepSync(this@MainActivity) {
                                    WorkManager.getInstance(this@MainActivity)
                                        .enqueue(OneTimeWorkRequestBuilder<NostrRelaySyncWorker>().build())
                                }
                            },
                            onDeleteMyData = {
                                scope.launch { LocalDb.clearLocalProfileAndInvalidateSim() }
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
    onRequestCallScreening: () -> Unit,
    onRequestUssdGuard: () -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestContacts: () -> Unit,
    onVerifySimOtp: (String) -> Unit,
    onRewardedDeepSync: () -> Unit,
    onDeleteMyData: () -> Unit
) {
    var displayName by remember { mutableStateOf("") }
    var phoneNumber by remember { mutableStateOf("") }
    var companyLocalOnly by remember { mutableStateOf("") }
    var contributeContacts by remember { mutableStateOf(false) }

    val contentWidth = if (isExpanded) 560.dp else Modifier.fillMaxWidth().let { 560.dp }
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = if (isExpanded) Alignment.CenterHorizontally else Alignment.Start
    ) {
        Text("InfiGuard Decentralized Shield", style = MaterialTheme.typography.headlineSmall)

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
            Text("Tablet Mode: Scam Link & Community Lookup active", style = MaterialTheme.typography.bodyMedium)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRewardedDeepSync) { Text("Deep Sync (Rewarded Ad)") }
            OutlinedButton(onClick = onDeleteMyData) { Text("Delete My Data") }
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
            Checkbox(checked = contributeContacts, onCheckedChange = { contributeContacts = it })
            Text("Opt-in: Share anonymized contact names")
        }

        Button(
            onClick = { if (phoneNumber.isNotBlank()) onVerifySimOtp(phoneNumber.trim()) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Save Profile & Verify SIM via OTP")
        }
    }
}
