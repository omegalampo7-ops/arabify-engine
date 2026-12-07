package com.omega.arabify

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicFontLicenseAuditTest {

    private val amiriLicense = File("src/main/assets/fonts/OFL-Amiri.txt").readText()

    @Test
    fun theDefinitionOfReservedFontNameIsNotAReservation() {
        // The OFL's DEFINITIONS section defines the term; only "with Reserved Font Name" reserves one.
        assertTrue(ArabicFontLicenseAudit.reservedFontNames(amiriLicense).isEmpty())
    }

    @Test
    fun aReservationIsReadInItsQuotedAndUnquotedForms() {
        val quoted = "Copyright 2020 X. This Font Software is licensed under the OFL, with Reserved Font Name \"Zain\"."
        val unquoted = "Copyright 2020 X, with Reserved Font Names Foo and Bar."

        assertEquals(listOf("Zain"), ArabicFontLicenseAudit.reservedFontNames(quoted))
        assertEquals(listOf("Foo", "Bar"), ArabicFontLicenseAudit.reservedFontNames(unquoted))
    }

    @Test
    fun aMergedFontThatKeepsAReservedNameIsRejected() {
        val license = "Copyright 2020 X, with Reserved Font Name \"Zain\"."
        val findings = ArabicFontLicenseAudit.assess(license, "Zain", "Zain")

        assertEquals(listOf("reserved_font_name_not_renamed"), findings.map { it.code })
        assertEquals(ArabicFontLicenseAudit.Severity.REJECT, findings.single().severity)
        assertTrue(findings.single().detail.contains("Arabify Arabic"))
    }

    @Test
    fun aRenamedMergeIsCleanAndAmiriNeedsNoRename() {
        val license = "Copyright 2020 X, with Reserved Font Name \"Zain\"."
        // A suffix is not a rename: the reserved name would still appear in the family name.
        assertEquals(
            listOf("reserved_font_name_not_renamed"),
            ArabicFontLicenseAudit.assess(license, "Zain", "Zain Arabic").map { it.code },
        )
        assertTrue(ArabicFontLicenseAudit.assess(license, "Zain", ArabicFontLicenseAudit.renamedFamily("Zain")).isEmpty())

        // What the shipped Amiri licence actually says: no reservation, so the name may be kept.
        assertTrue(ArabicFontLicenseAudit.assess(amiriLicense, "Amiri", "Amiri").isEmpty())
    }

    @Test
    fun aMissingLicenceIsUnverifiedNeverSafe() {
        for (license in listOf(null, "", "   ")) {
            val findings = ArabicFontLicenseAudit.assess(license, "Cairo", "Cairo Arabic")
            assertEquals(listOf("license_unverified"), findings.map { it.code })
            assertEquals(ArabicFontLicenseAudit.Severity.FLAG, findings.single().severity)
        }
    }
}
