package com.omega.arabify

import org.junit.Assert.*
import org.junit.Test

class HonestyCopyTest {
    @Test fun unsupportedWhenNoPathCanAct() {
        assertFalse(HonestyCopy.isSupported(GameEngine.UNKNOWN, emptyList()))
        assertFalse(HonestyCopy.isSupported(GameEngine.UNREAL, emptyList()))
        assertFalse(HonestyCopy.isSupported(GameEngine.GODOT, emptyList()))
        assertTrue(HonestyCopy.isSupported(GameEngine.ANDROID, emptyList()))
        assertTrue(HonestyCopy.isSupported(GameEngine.UNITY, emptyList()))
        assertTrue(HonestyCopy.isSupported(GameEngine.UNKNOWN, listOf("assets/bundle.properties")))
    }

    @Test fun unsupportedMessageSaysSoAndPromisesNoChange() {
        val m = HonestyCopy.unsupportedMessage("Unreal Engine")
        assertTrue(m.contains("لا يستطيع تعريب"))
        assertTrue(m.contains("لن نعدّل أي شيء"))
        assertTrue(m.contains("Unreal Engine"))
        assertFalse(m.contains("جميع الألعاب"))
    }

    @Test fun deleteWarningSaysSavesGoAndBackupIsNotSaves() {
        assertTrue(HonestyCopy.DELETE_WARNING.contains("تقدمك وملفات الحفظ"))
        assertTrue(HonestyCopy.DELETE_WARNING.contains("لا يستطيع نسخ ملفات الحفظ"))
        assertTrue(HonestyCopy.BACKUP_SCOPE.contains("لا تشمل تقدمك"))
    }

    @Test fun startDialogNoLongerClaimsTheOriginalIsNeverChanged() {
        val m = HonestyCopy.startDialog("Minesweeper")
        assertFalse(m.contains("لن يتم تغيير التطبيق الأصلي"))
        assertTrue(m.contains("حذف اللعبة الأصلية"))
        assertTrue(m.contains("Minesweeper"))
    }

    @Test fun permissionCopyTellsWhyAndWhatToTap() {
        assertTrue(HonestyCopy.INSTALL_PERMISSION_BODY.contains("السماح من هذا المصدر"))
        assertTrue(HonestyCopy.INSTALL_PERMISSION_BODY.contains(HonestyCopy.INSTALL_PERMISSION_OPEN))
        assertTrue(HonestyCopy.INSTALL_PERMISSION_BODY.contains("لأن النسخة المعربة"))
    }
}
