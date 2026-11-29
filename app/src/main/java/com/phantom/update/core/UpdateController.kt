package com.phantom.update.core

import android.app.Activity
import android.app.DownloadManager
import android.content.Intent
import androidx.compose.runtime.*
import kotlinx.coroutines.*

/** UI state can be recreated at any time. DownloadManager and UpdateStore own durable state. */
class UpdateController(
    private val store: UpdateStore,
    private val scope: CoroutineScope,
    private val compare: (String,String) -> Int,
    private val latest: suspend (Boolean) -> UpdateAsset?
) {
    val version = store.version
    var release by mutableStateOf<UpdateAsset?>(null); private set
    var pending by mutableStateOf<PendingUpdate?>(null); private set
    var busy by mutableStateOf(false); private set
    var checkingFile by mutableStateOf(false); private set
    var installing by mutableStateOf(false); private set
    var ready by mutableStateOf(false); private set
    var progress by mutableStateOf<Float?>(null); private set
    var status by mutableStateOf("ตรวจสอบจาก GitHub Release ทางการ"); private set
    var prompt by mutableStateOf(false)
    var readyDialog by mutableStateOf(false)
    var betaSelected by mutableStateOf(false); private set
    private var pollJob: Job? = null
    private var restored = false
    private var offered: String? = null
    private val canAct get() = !busy && !checkingFile && !installing
    val downloading get() = pending != null && !ready && !checkingFile
    private fun launchAction(block: suspend () -> Unit) {
        if (!canAct) return
        busy = true
        scope.launch {
            try {
                pollJob?.cancelAndJoin()
                block()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = "ดำเนินการไม่สำเร็จ: " + (e.message ?: "กรุณาลองใหม่") }
            finally {
                busy = false
                if (pending != null && !ready && !installing) poll(false)
            }
        }
    }
    fun restore(automatic: Boolean = false) = launchAction {
        if (restored) return@launchAction
        restored = true
        pending = store.active()
        val previous = store.previousResult()
        if (pending != null) {
            betaSelected = pending!!.beta
            status = previous ?: "กู้สถานะดาวน์โหลดเดิมแล้ว"
        }
        // Normal startup uses stable, unless explicitly resuming a beta download.
        try { refresh(betaSelected, automatic && pending == null) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            status = previous ?: "ตรวจสอบไม่สำเร็จ: " + (e.message ?: "เชื่อมต่อไม่ได้")
        }
        if (previous != null && (pending != null || release == null)) status = previous
    }
    private suspend fun refresh(includeBeta: Boolean, automatic: Boolean) {
        val found = latest(includeBeta)
        betaSelected = includeBeta
        release = found
        val p = pending
        if (p != null && found != null && UpdateRules.obsolete(p.asset,found,compare)) {
            store.discard(p)
            pending = null; ready = false; progress = null; readyDialog = false
            status = "มีไฟล์อัปเดตใหม่กว่า ยกเลิกไฟล์เดิมแล้ว"
        } else {
            status = when {
                p != null && ready -> "APK v${p.asset.version} พร้อมติดตั้ง"
                p != null -> "กำลังตรวจสอบสถานะดาวน์โหลด v${p.asset.version}"
                found == null -> "เป็นเวอร์ชันล่าสุดแล้ว"
                else -> "มีอัปเดตใหม่ v${found.version}"
            }
        }
        if (automatic && pending == null && found != null && offered != found.version) {
            offered = found.version
            prompt = true
        }
    }
    fun check(includeBeta: Boolean = false) = launchAction {
        status = "กำลังตรวจสอบ..."
        val active = store.active()
        if (active?.id != pending?.id) { ready = false; progress = null; readyDialog = false }
        pending = active
        refresh(includeBeta,false)
    }
    fun download() = launchAction {
        prompt = false; readyDialog = false
        val selected = latest(betaSelected)
        release = selected
        if (selected == null) { status = "เป็นเวอร์ชันล่าสุดแล้ว"; return@launchAction }
        val old = pending
        if (old != null && old.asset.sameFile(selected)) {
            if (ready) readyDialog = true
            else status = "กำลังดาวน์โหลดต่อ"
            return@launchAction
        }
        status = "กำลังเตรียมดาวน์โหลด"
        try {
            val next = store.start(selected,betaSelected)
            pending = next; ready = false; progress = null
            status = "กำลังดาวน์โหลด v${selected.version}"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            pending = store.active(); ready = false; progress = null
            throw e
        }
    }
    private fun poll(showReady: Boolean) {
        if (pollJob?.isActive == true || pending == null || ready || installing) return
        pollJob = scope.launch {
            val p = pending ?: return@launch
            while (pending?.id == p.id && !ready && !installing) {
                try {
                    val current = store.progress(p)
                    if (pending?.id != p.id) break
                    when (current?.status) {
                        null, DownloadManager.STATUS_FAILED -> {
                            store.discard(p)
                            pending = null; ready = false; progress = null
                            status = if (current?.reason == DownloadManager.ERROR_INSUFFICIENT_SPACE)
                                "ดาวน์โหลดไม่สำเร็จ: พื้นที่ไม่พอ กรุณาเพิ่มพื้นที่แล้วลองใหม่"
                            else "ไม่พบไฟล์หรืองานดาวน์โหลดล้มเหลว กรุณาดาวน์โหลดใหม่"
                            break
                        }
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            checkingFile = true
                            try {
                                store.verify(p)
                                if (pending?.id != p.id) break
                                ready = true; progress = 1f
                                status = store.previousResult() ?: "ดาวน์โหลดและตรวจสอบ APK v${p.asset.version} สำเร็จ"
                                // Never interrupt a camera session just because a background download finished.
                                // The Settings install button explicitly opens the confirmation.
                                readyDialog = showReady
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                store.discard(p); pending = null; ready = false; progress = null
                                status = "ไฟล์ไม่ผ่านการตรวจสอบ กรุณาดาวน์โหลดใหม่: " + (e.message ?: "")
                            } finally { checkingFile = false }
                            break
                        }
                        else -> {
                            progress = if (current.total > 0) (current.done.toFloat()/current.total).coerceIn(0f,1f) else null
                            status = if (current.status == DownloadManager.STATUS_PAUSED)
                                "พักการดาวน์โหลด รอ Android ดำเนินการต่อ"
                            else if (current.total > 0) "กำลังดาวน์โหลด ${current.done/1048576} / ${current.total/1048576} MB"
                            else "กำลังเตรียมดาวน์โหลดผ่าน Android"
                        }
                    }
                    delay(850)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    status = "ตรวจสอบดาวน์โหลดไม่ได้: " + (e.message ?: "กรุณาตรวจสอบใหม่")
                    break
                }
            }
        }
    }
    fun requestInstall(launch: (Intent) -> Unit) = launchAction {
        val p = pending ?: return@launchAction
        if (!ready) return@launchAction
        readyDialog = false
        status = "ตรวจสอบ Release ล่าสุดก่อนติดตั้ง"
        // Always use the actual pending channel, not the most recent Settings button.
        val current = latest(p.beta)
        release = current
        if (current == null || !p.asset.sameFile(current)) {
            store.discard(p)
            pending = null; ready = false; progress = null
            betaSelected = p.beta
            status = "ไฟล์เดิมไม่ตรงกับ Release ล่าสุด กรุณาดาวน์โหลดรุ่นใหม่"
            return@launchAction
        }
        status = "ตรวจสอบและเตรียม APK สำหรับ Android"
        val prepared = try { store.prepare(p) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            // A storage/permission failure does not require losing an otherwise valid download.
            try { store.verify(p) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { store.discard(p); pending = null; ready = false; progress = null }
            throw e
        }
        installing = true
        try {
            launch(prepared.intent)
            status = "รอผลการติดตั้งจาก Android"
        } catch (e: Exception) {
            installing = false
            status = store.finish(Activity.RESULT_CANCELED) + ": " + (e.message ?: "")
        }
    }
    fun installationResult(result: Int) {
        installing = false
        busy = true
        scope.launch {
            try {
                pollJob?.cancelAndJoin()
                status = store.finish(result)
                pending = store.active()
                ready = false
                readyDialog = false
                progress = null
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = "ยังตรวจผลติดตั้งไม่ได้: " + (e.message ?: "") }
            finally {
                busy = false
                if (pending != null) poll(false)
            }
        }
    }
    fun permissionDenied() { status = "ยังไม่ได้อนุญาตติดตั้งจากแหล่งนี้ สามารถกลับมาลองใหม่ได้" }
    fun discard() = launchAction {
        pending?.let { store.discard(it) }
        pending = null; ready = false; readyDialog = false; progress = null
        status = "ล้างเฉพาะไฟล์อัปเดตแล้ว สามารถดาวน์โหลดใหม่ได้"
    }
}
