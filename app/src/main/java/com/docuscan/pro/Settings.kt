package com.docuscan.pro

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.foundation.horizontalScroll

class AppSettings(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("docuscan", Context.MODE_PRIVATE)
    var theme by mutableIntStateOf(prefs.getInt("theme", 0))        // 0 System, 1 Light, 2 Dark
    var letter by mutableStateOf(prefs.getBoolean("letter", false))  // false = A4, true = Letter
    var quality by mutableIntStateOf(prefs.getInt("quality", 80))
    var autoSave by mutableStateOf(prefs.getBoolean("autoSave", false))

    fun save() {
        prefs.edit()
            .putInt("theme", theme)
            .putBoolean("letter", letter)
            .putInt("quality", quality)
            .putBoolean("autoSave", autoSave)
            .apply()
    }
}

@Composable
fun SettingsTab(settings: AppSettings, onWipe: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }

    LaunchedEffect(settings.theme, settings.letter, settings.quality, settings.autoSave) {
        settings.save()
    }

    Column(
        Modifier.fillMaxSize().padding(14.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Theme", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("System", "Light", "Dark", "Green", "Red").forEachIndexed { i, label ->
                FilterChip(
                    selected = settings.theme == i,
                    onClick = { settings.theme = i },
                    label = { Text(label) }
                )
            }
        }

        Text("Default paper", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !settings.letter, onClick = { settings.letter = false }, label = { Text("A4") })
            FilterChip(selected = settings.letter, onClick = { settings.letter = true }, label = { Text("Letter") })
        }

        Text("Default image quality ${settings.quality}", style = MaterialTheme.typography.titleMedium)
        Slider(
            value = settings.quality.toFloat(),
            onValueChange = { settings.quality = it.roundToInt() },
            valueRange = 30f..100f
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = settings.autoSave, onCheckedChange = { settings.autoSave = it })
            Text("PDF download ke baad library mein bhi save karein")
        }

        Text("Privacy", style = MaterialTheme.typography.titleMedium)
        Text(
            "Scans is device par process hote hain aur app ki private storage mein save hote hain. Kuch bhi upload nahi hota.",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedButton(onClick = { confirm = true }) { Text("Delete all saved documents") }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Sab saved documents delete karein?") },
            text = { Text("Ye wapas nahi hoga.") },
            confirmButton = {
                TextButton(onClick = {
                    onWipe()
                    confirm = false
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}
