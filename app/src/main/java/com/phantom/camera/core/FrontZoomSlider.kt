package com.phantom.camera.core

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun FrontZoomSlider(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var value by remember(context) { mutableStateOf(CameraFraming.savedZoom(context)) }
    fun update(next: Int) {
        val bounded = CameraFraming.clampZoom(next)
        if (bounded == value) return
        value = bounded
        CameraFraming.saveZoom(context, bounded)
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("ซูมกล้องหน้า", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(String.format(Locale.US, "%.2fx", value / 100f),
                style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Text("ใช้กับภาพตัวอย่างและภาพที่ถ่ายใหม่ บันทึกค่าอัตโนมัติ",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(
            value = value.toFloat(),
            onValueChange = { update(it.roundToInt()) },
            valueRange = CameraFraming.MIN_ZOOM.toFloat()..CameraFraming.MAX_ZOOM.toFloat(),
            steps = CameraFraming.MAX_ZOOM - CameraFraming.MIN_ZOOM - 1,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "ระดับซูมกล้องหน้า" }
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("1.00x", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { update(CameraFraming.DEFAULT_ZOOM) },
                enabled = value != CameraFraming.DEFAULT_ZOOM) { Text("ค่าเริ่มต้น") }
            Text("1.35x", style = MaterialTheme.typography.labelMedium)
        }
    }
}
