package com.phantom.update.core

import android.app.Activity
import org.junit.Assert.*
import org.junit.Test

class UpdateRulesTest {
    private val old = UpdateAsset("1.69-beta.1",
        "https://github.com/example/app/releases/download/v1.69-beta.1/app.apk", 1048576, "a".repeat(64))
    private fun order(a: String, b: String) = when {
        a.removePrefix("v") == b.removePrefix("v") -> 0
        a == "1.69-beta.2" && b == "1.69-beta.1" -> 1
        a == "1.69" && b == "1.69-beta.1" -> 1
        else -> -1
    }
    @Test fun replacesStaleAndRepublishedApkButNotUnchangedMetadata() {
        assertTrue(UpdateRules.obsolete(old,old.copy(version="1.69-beta.2"),::order))
        assertTrue(UpdateRules.obsolete(old,old.copy(version="1.69"),::order))
        assertTrue(UpdateRules.obsolete(old,old.copy(sha256="b".repeat(64)),::order))
        assertTrue(UpdateRules.obsolete(old,old.copy(size=old.size+1),::order))
        assertTrue(UpdateRules.obsolete(old,old.copy(url=old.url+"2"),::order))
        assertFalse(UpdateRules.obsolete(old,old.copy(title="new title",notes="new notes"),::order))
        assertFalse(UpdateRules.obsolete(old,old.copy(version="1.68"),::order))
        assertTrue(old.sameFile(old.copy(version="v1.69-beta.1",sha256="A".repeat(64))))
    }
    @Test fun neverReportsSuccessWithoutInstalledVersionCode() {
        assertFalse(UpdateRules.confirmedInstall(70,71))
        assertFalse(UpdateRules.confirmedInstall(71,-1))
        assertTrue(UpdateRules.confirmedInstall(71,71))
        assertTrue(UpdateRules.confirmedInstall(72,71))
        assertNotEquals("ติดตั้งอัปเดตสำเร็จ", UpdateRules.resultText(Activity.RESULT_OK,70,71))
        assertNotEquals("ติดตั้งอัปเดตสำเร็จ", UpdateRules.resultText(Activity.RESULT_CANCELED,70,71))
        assertNotEquals("ติดตั้งอัปเดตสำเร็จ", UpdateRules.resultText(Activity.RESULT_FIRST_USER,70,71))
        assertEquals("ติดตั้งอัปเดตสำเร็จ", UpdateRules.resultText(Activity.RESULT_CANCELED,71,71))
    }
    @Test fun rejectsDowngradeAndEqualVersionCode() {
        assertFalse(UpdateRules.canUpgrade(71,70))
        assertFalse(UpdateRules.canUpgrade(71,71))
        assertTrue(UpdateRules.canUpgrade(71,72))
        assertFalse(UpdateRules.canUpgrade(-1,72))
    }
    @Test fun diskBudgetIncludesCopyAndInstallerReserve() {
        assertEquals(100L*1024*1024+UpdateRules.RESERVE,UpdateRules.requiredDownloadSpace(100L*1024*1024))
        assertEquals(800L*1024*1024+UpdateRules.RESERVE,UpdateRules.requiredInstallSpace(400L*1024*1024))
    }
}
