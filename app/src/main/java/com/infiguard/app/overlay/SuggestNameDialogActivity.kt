package com.infiguard.app.overlay

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.infiguard.app.ads.PopupNativeAd
import com.infiguard.app.crypto.KeyManager

class SuggestNameDialogActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val e164 = intent.getStringExtra("extra_e164") ?: return finish()
        val prefill = intent.getStringExtra("extra_prefill") ?: ""

        setContent {
            var name by remember { mutableStateOf(prefill) }
            MaterialTheme {
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("Suggest Caller Name") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Number: $e164", style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it.take(40) },
                                label = { Text("e.g., Ramesh Electrician") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            PopupNativeAd()
                        }
                    },
                    confirmButton = {
                        Button(onClick = {
                            AfterCallNameSuggester.submitSuggestedNameAsync(
                                applicationContext,
                                e164,
                                name,
                                KeyManager.getPubKeyHex(applicationContext),
                                KeyManager.getPrivateKey(applicationContext)
                            )
                            finish()
                        }) { Text("Submit") }
                    },
                    dismissButton = {
                        TextButton(onClick = { finish() }) { Text("Cancel") }
                    }
                )
            }
        }
    }
}
