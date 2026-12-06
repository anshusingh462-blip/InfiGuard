package com.infiguard.app.overlay

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.infiguard.app.ads.PopupNativeAd
import com.infiguard.app.screening.CallerSearchEngine
import com.infiguard.app.screening.CallerSearchResult

class CallDetailPopupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val e164 = intent.getStringExtra("extra_e164") ?: ""
        val initialName = intent.getStringExtra("extra_name") ?: "Unknown Caller"
        val initialSubtitle = intent.getStringExtra("extra_subtitle") ?: ""

        setContent {
            var info by remember {
                mutableStateOf(CallerSearchResult(e164, initialName, initialSubtitle))
            }
            LaunchedEffect(e164) {
                if (e164.isNotBlank() && e164 != "Incoming Call") {
                    CallerSearchEngine.search(e164).firstOrNull()?.let { info = it }
                }
            }
            MaterialTheme(colorScheme = darkColorScheme(surface = Color(0xFF131D31), onSurface = Color(0xFFF1F5F9))) {
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("Caller Details") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(info.matchedName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (info.query.isNotBlank()) {
                                Text("Number: ${info.query}", style = MaterialTheme.typography.bodyMedium)
                            }
                            if (info.statusLabel.isNotBlank()) {
                                Text("Status: ${info.statusLabel}", style = MaterialTheme.typography.bodySmall, color = Color(0xFF38BDF8))
                            }
                            if (info.details.isNotBlank()) {
                                Text(info.details, style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                            }
                            Spacer(Modifier.height(4.dp))
                            PopupNativeAd()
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
