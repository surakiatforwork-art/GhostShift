package com.phantom.camera.core

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Visible only while work is pending; camera viewport and existing controls are unchanged. */
@Composable
fun CaptureQueueIndicator(status: CaptureQueueStatus, onRetry: () -> Unit) {
    if (status.pending == 0) return
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!status.blocked) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(
            if (status.blocked) "บันทึกไม่สำเร็จ · รอ ${status.pending} ภาพ"
            else "กำลังบันทึก ${status.pending} ภาพ",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall
        )
        if (status.blocked) TextButton(onClick = onRetry) { Text("ลองใหม่") }
    }
}
