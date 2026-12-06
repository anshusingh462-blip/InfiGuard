package com.infiguard.app.profile

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

object BiometricLockHelper {
    fun authenticateForSimBind(
        activity: FragmentActivity,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit
    ) {
        if (!FeatureFlags.ENABLE_BIOMETRIC_BIND_LOCK) {
            onSuccess()
            return
        }
        try {
            val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
            } else {
                BiometricManager.Authenticators.BIOMETRIC_WEAK
            }

            val canAuth = BiometricManager.from(activity).canAuthenticate(authenticators)
            if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
                onSuccess()
                return
            }

            val executor = ContextCompat.getMainExecutor(activity)
            val prompt = BiometricPrompt(activity, executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onFailure("Biometric check cancelled: $errString")
                }
            })

            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle("Verify Device Owner")
                .setSubtitle("Confirm fingerprint or PIN to bind your SIM & InfiGuard identity")
                .setAllowedAuthenticators(authenticators)
                .apply {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        setNegativeButtonText("Skip")
                    }
                }
                .build()

            prompt.authenticate(info)
        } catch (_: Throwable) {
            // Fallback cleanly on OEM ROMs where BiometricPrompt throws
            onSuccess()
        }
    }
}
