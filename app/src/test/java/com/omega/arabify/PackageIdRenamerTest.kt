package com.omega.arabify

import com.reandroid.apk.ApkModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PackageIdRenamerTest {
    @Test
    fun alongsideNameSitsUnderTheOriginal() {
        assertEquals(
            "com.joeld.minesweeper.arabify",
            PackageIdRenamer.alongsidePackageName("com.joeld.minesweeper"),
        )
    }

    @Test
    fun rewriteChangesManifestAndTableAndLeavesTheSourceAlone() {
        val fixture = ArscFixtureBuilder.build()
        val output = File.createTempFile("arabify-alongside", ".apk")
        val newName = "com.omega.arabify.arscfixture.arabify"

        PackageIdRenamer.rewritePackageName(fixture, output, newName)

        assertTrue("no output written", output.isFile && output.length() > 0)
        ApkModule.loadApkFile(output).use { module ->
            module.setLoadDefaultFramework(false)
            assertEquals(newName, module.androidManifestBlock?.packageName)
            val names = module.getTableBlock()?.listPackages()?.map { it.name }.orEmpty()
            assertTrue(names.toString(), names.isNotEmpty())
            assertTrue(names.toString(), names.all { it == newName })
        }
        ApkModule.loadApkFile(fixture).use { module ->
            module.setLoadDefaultFramework(false)
            assertEquals("com.omega.arabify.arscfixture", module.androidManifestBlock?.packageName)
        }
    }

    @Test
    fun permissionNamesThatCarryTheOldPackageIdMoveWithIt() {
        val old = "com.vendor.puzzle"
        val new = PackageIdRenamer.alongsidePackageName(old)
        assertEquals(
            "com.vendor.puzzle.arabify.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            PackageIdRenamer.renamedPermissionName(old, new, "com.vendor.puzzle.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"),
        )
        assertEquals(
            "com.vendor.puzzle.arabify.CUSTOM_ALLOW",
            PackageIdRenamer.renamedPermissionName(old, new, "com.vendor.puzzle.CUSTOM_ALLOW"),
        )
    }

    @Test
    fun providerAuthoritiesRenameOnlyOwnedEntriesAndPreserveFormatting() {
        val old = "com.vendor.puzzle"
        val new = PackageIdRenamer.alongsidePackageName(old)
        assertEquals(
            "  $new.files ; com.android.providers.media.documents;\t$new.cache;",
            PackageIdRenamer.renameProviderAuthorities(
                old,
                new,
                "  $old.files ; com.android.providers.media.documents;\t$old.cache;",
            ),
        )
    }

    @Test
    fun providerAuthoritiesPreserveEmptyAndTrailingEntries() {
        val old = "com.vendor.puzzle"
        val new = PackageIdRenamer.alongsidePackageName(old)
        assertEquals(
            "$new.files;;",
            PackageIdRenamer.renameProviderAuthorities(old, new, "$old.files;;"),
        )
        assertEquals(
            "com.vendor.puzzle2.files;",
            PackageIdRenamer.renameProviderAuthorities(old, new, "com.vendor.puzzle2.files;"),
        )
        assertEquals(
            "androidx.core.fileprovider",
            PackageIdRenamer.renameProviderAuthorities(old, new, "androidx.core.fileprovider"),
        )
        assertEquals(
            "  ;$new.files",
            PackageIdRenamer.renameProviderAuthorities(old, new, "  ;$old.files"),
        )
    }

    @Test
    fun permissionsFromOtherPackagesAreLeftAlone() {
        val old = "com.vendor.puzzle"
        val new = PackageIdRenamer.alongsidePackageName(old)
        assertNull(PackageIdRenamer.renamedPermissionName(old, new, "android.permission.INTERNET"))
        assertNull(PackageIdRenamer.renamedPermissionName(old, new, "com.vendor.other.CUSTOM_ALLOW"))
        assertNull(PackageIdRenamer.renamedPermissionName(old, new, "com.vendor.puzzle2.CUSTOM_ALLOW"))
    }

    @Test
    fun rewriteMovesProviderAuthoritiesAndPermissionsInTheRealManifest() {
        val fixture = ArscFixtureBuilder.build()
        val output = File.createTempFile("arabify-alongside-manifest", ".apk")
        val newName = "com.omega.arabify.arscfixture.arabify"
        PackageIdRenamer.rewritePackageName(fixture, output, newName)
        ApkModule.loadApkFile(output).use { module ->
            module.setLoadDefaultFramework(false)
            val manifest = module.androidManifestBlock!!
            val authorities = manifest.getApplicationElement()!!.listElements("provider")
                .flatMap { p -> p.getAttributes().asSequence().filter { it.name == "authorities" }.map { it.valueAsString }.toList() }
            assertEquals(listOf("$newName.androidx-startup;com.other.sdk.authority"), authorities)
            val perms = manifest.getManifestElement()!!.listElements("permission")
                .flatMap { p -> p.getAttributes().asSequence().filter { it.name == "name" }.map { it.valueAsString }.toList() }
            assertEquals(listOf("$newName.OWN_PERMISSION"), perms)
            assertTrue(manifest.usesPermissions.toString(), manifest.usesPermissions.contains("$newName.OWN_PERMISSION"))
            assertTrue(manifest.usesPermissions.toString(), manifest.usesPermissions.none { it.startsWith("com.omega.arabify.arscfixture.") && !it.startsWith("$newName.") })
        }
    }
}
