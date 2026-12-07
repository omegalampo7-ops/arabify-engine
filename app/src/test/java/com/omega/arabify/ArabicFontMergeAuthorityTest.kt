package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Who may a font merge rest on when the game shipped no licence for its font? The rule is narrow on purpose:
 * the owner's own build, handed to the owner, never redistributed by us - and never when the licence text we do
 * have forbids derivative works. Anything unclear refuses.
 */
class ArabicFontMergeAuthorityTest {

    private val sourceLicence = """
        Copyright 2015 The Amiri Project Authors.
        This Font Software is licensed under the SIL Open Font License, Version 1.1.
    """.trimIndent()

    private fun blocking(gameLicence: String?, authority: FontMergeLicence.Authority) =
        FontMergeLicence.blocking(
            gameLicence = gameLicence,
            gameFamily = "fontello",
            sourceLicence = sourceLicence,
            sourceFamily = "Noto Naskh Arabic",
            mergedFamily = "fontello",
            authority = authority,
        )

    @Test
    fun theOwnersOwnBuildMayMergeAFontWithNoLicenceText() {
        assertNull(
            "an owner's local build is exactly the case the rule allows",
            blocking(gameLicence = null, authority = FontMergeLicence.Authority.OWNER_LOCAL_BUILD),
        )
    }

    @Test
    fun aDistributedBuildMayNot() {
        val finding = blocking(gameLicence = null, authority = FontMergeLicence.Authority.DISTRIBUTED_BUILD)
        assertNotNull("a distributed build must not ship an unlicensed merged font", finding)
        assertEquals("license_unverified", finding!!.code)
    }

    @Test
    fun anUnclearRecipientMayNot() {
        val finding = blocking(gameLicence = null, authority = FontMergeLicence.Authority.UNCLEAR)
        assertNotNull("an unknown recipient is not the owner", finding)
        assertEquals("license_unverified", finding!!.code)
    }

    @Test
    fun aLicenceThatForbidsDerivativesIsRefusedEvenForTheOwner() {
        val forbidding = "Copyright 2020 Someone. This font may not be modified, and no derivative works are permitted."
        val finding = blocking(gameLicence = forbidding, authority = FontMergeLicence.Authority.OWNER_LOCAL_BUILD)
        assertNotNull("a licence that forbids modification outranks the owner rule", finding)
        assertEquals("font_licence_forbids_derivatives", finding!!.code)
    }

    @Test
    fun theGlyphSourceAlwaysNeedsALicence() {
        val finding = FontMergeLicence.blocking(
            gameLicence = null,
            gameFamily = "fontello",
            sourceLicence = null,
            sourceFamily = "Noto Naskh Arabic",
            mergedFamily = "fontello",
            authority = FontMergeLicence.Authority.OWNER_LOCAL_BUILD,
        )
        assertNotNull("the glyphs being copied in must be licensed whatever the authority", finding)
        assertEquals("license_unverified", finding!!.code)
    }
}
