package com.phantom.ghostshift.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import com.phantom.ghostshift.system.AppUpdater
import com.phantom.ghostshift.ui.theme.*
import com.phantom.update.core.*

val LocalUpdateState = compositionLocalOf<UpdateController?> { null }

@Composable
fun UpdateHost(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = remember(context, scope) {
        UpdateController(
            UpdateStore(context, "ghost_official_updates", "ghost-update-", "GhostShift",
                context.packageName + ".fileprovider", AppUpdater::compareVersions),
            scope, AppUpdater::compareVersions
        ) { beta ->
            AppUpdater.check(context.applicationContext, beta)?.let {
                UpdateAsset(it.version,it.url,it.size,requireNotNull(it.digest).removePrefix("sha256:"))
            }
        }
    }
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        state.installationResult(it.resultCode)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) state.readyDialog = true
        else state.permissionDenied()
    }
    fun install() {
        if (context.packageManager.canRequestPackageInstalls()) state.requestInstall { installer.launch(it) }
        else {
            state.readyDialog = false
            try { permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + context.packageName))) }
            catch (_: Exception) { state.permissionDenied() }
        }
    }
    LaunchedEffect(state) { state.restore(automatic = true) }
    CompositionLocalProvider(LocalUpdateState provides state) {
        content()
        if (state.prompt) GhostDialog(
            onDismissRequest = { state.prompt = false },
            kind = DialogKind.Update,
            title = { Text("มีอัปเดต GhostShift") },
            text = { Text("เวอร์ชันใหม่ v" + state.release?.version + " พร้อมดาวน์โหลด สามารถใช้งานแอปต่อระหว่างดาวน์โหลดได้") },
            confirmButton = { GhostDialogButton(onClick = { state.download() }) { Text("อัปเดต") } },
            dismissButton = { GhostDialogButton(tone = UtilityTone.Neutral, onClick = { state.prompt = false }) { Text("ภายหลัง") } }
        )
        if (state.ready && state.readyDialog && !state.installing && !state.busy) GhostDialog(
            onDismissRequest = { state.readyDialog = false },
            kind = DialogKind.Success,
            title = { Text("พร้อมติดตั้ง") },
            text = { Text("ตรวจสอบ APK แล้ว Android จะขอให้ยืนยันการติดตั้งทับแอปเดิม ไม่ต้องถอนการติดตั้ง") },
            confirmButton = { GhostDialogButton(onClick = { install() }) { Text("ติดตั้ง") } },
            dismissButton = { GhostDialogButton(tone = UtilityTone.Neutral, onClick = { state.readyDialog = false }) { Text("ภายหลัง") } }
        )
    }
}

@Composable
fun UpdateSettingsCard() {
    val state = LocalUpdateState.current ?: return
    val enabled = !state.busy && !state.checkingFile && !state.installing
    MintCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("อัปเดตแอป", style = MaterialTheme.typography.titleMedium, color = MintText, fontWeight = FontWeight.Bold)
            Text("GhostShift v" + state.version, color = MintText)
            if (state.status.isNotBlank()) Text(state.status, style = MaterialTheme.typography.bodySmall, color = MintMuted)
            if (state.downloading) {
                val progress = state.progress
                if (progress != null) {
                    LinearProgressIndicator(progress = progress, modifier = Modifier.fillMaxWidth())
                    Text("${(progress * 100).toInt()}%")
                } else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.checkingFile || state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { state.check() }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("ตรวจสอบการอัปเดต") }
            OutlinedButton(onClick = { state.check(includeBeta = true) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text("ตรวจสอบรุ่น Beta (สมัครใจ)") }
            if (state.ready) Button(onClick = { state.readyDialog = true }, enabled = enabled, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = MintAccent)) { Text("ติดตั้ง APK v" + state.pending?.asset?.version) }
            if (state.release != null && state.pending == null) Button(onClick = { state.download() }, enabled = enabled,
                modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MintAccent)) { Text("อัปเดตเป็น v" + state.release?.version) }
            if (state.pending != null) OutlinedButton(onClick = { state.discard() }, enabled = enabled,
                modifier = Modifier.fillMaxWidth()) { Text("ล้างไฟล์อัปเดต / ดาวน์โหลดใหม่") }
        }
    }
}
