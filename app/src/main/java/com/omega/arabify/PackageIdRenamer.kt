package com.omega.arabify

import com.reandroid.apk.ApkModule
import java.io.File

/**
 * Installs the Arabic copy next to the original instead of replacing it.
 *
 * The original game keeps its package id, its data and its progress. The Arabic copy gets a
 * different package id, so Android treats it as a separate app: nothing has to be uninstalled, and
 * the system installer never deletes anything. The copy starts with its own empty data, which is
 * why the app says so before it starts.
 */
internal object PackageIdRenamer {
    /** The package id the Arabic copy is installed under, next to the untouched original. */
    fun alongsidePackageName(packageName: String): String = "$packageName.arabify"

    /**
     * Manifest tags that declare or reference a permission name.
     *
     * Android refuses to install a package whose manifest declares a permission that another
     * installed package already defines: INSTALL_FAILED_DUPLICATE_PERMISSION. Renaming only the
     * package id leaves names like com.joeld.minesweeper.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
     * in place, so they have to move with it.
     */
    private val PERMISSION_TAGS = listOf(
        "permission",
        "permission-group",
        "permission-tree",
        "uses-permission",
        "uses-permission-sdk-23",
    )

    /**
     * The new name for a permission that carries the old package id, or null when the name does not
     * belong to the old package and must be left alone (android.permission.*, for example).
     */
    fun renamedPermissionName(oldPackageName: String, newPackageName: String, permissionName: String): String? {
        if (oldPackageName.isBlank() || permissionName.isEmpty()) return null
        if (permissionName != oldPackageName && !permissionName.startsWith("$oldPackageName.")) return null
        val suffix = permissionName.removePrefix(oldPackageName)
        val renamed = newPackageName + suffix
        return if (renamed == permissionName) null else renamed
    }

    /**
     * Rewrites the manifest package and every resources table package of [inputApk] into
     * [outputApk]. Permission names that carry the old package id move with it. The result is
     * unsigned; the caller signs it like any other output.
     */
    fun rewritePackageName(inputApk: File, outputApk: File, newPackageName: String) {
        require(newPackageName.isNotBlank()) { "اسم الحزمة الجديد فاضي." }
        ApkModule.loadApkFile(inputApk).use { module ->
            module.setLoadDefaultFramework(false)
            val manifest = module.androidManifestBlock
                ?: error("لم يتم العثور على AndroidManifest داخل النسخة المعربة.")
            val oldPackageName = manifest.getPackageName().orEmpty()
            manifest.setPackageName(newPackageName)
            renamePermissionNames(manifest, oldPackageName, newPackageName)
            module.getTableBlock()?.listPackages()?.forEach { it.setName(newPackageName) }
            module.refreshTable()
            // A renamed APK is signed again, so the old v1 signature files must go with the old
            // signature block; leaving them in place gives the installer a broken archive.
            module.getInputSources().map { it.alias }.filter { path ->
                path.startsWith("META-INF/", ignoreCase = true) &&
                    listOf(".RSA", ".DSA", ".EC", ".SF", ".MF").any { path.endsWith(it, ignoreCase = true) }
            }.forEach { module.removeInputSource(it) }
            module.setApkSignatureBlock(null)
            outputApk.parentFile?.mkdirs()
            module.writeApk(outputApk)
        }
    }


    /**
     * Renames only authorities rooted at the old package id. Delimiters and whitespace are
     * preserved exactly: authorities owned by SDKs or other packages must remain untouched.
     */
    internal fun renameProviderAuthorities(
        oldPackageName: String,
        newPackageName: String,
        authorities: String,
    ): String {
        if (oldPackageName.isBlank() || authorities.isEmpty()) return authorities
        return buildString(authorities.length + newPackageName.length) {
            var start = 0
            while (start <= authorities.length) {
                val separator = authorities.indexOf(';', start)
                val end = if (separator < 0) authorities.length else separator
                val part = authorities.substring(start, end)
                val coreStart = part.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) part.length else it }
                val coreEnd = part.indexOfLast { !it.isWhitespace() }.let { if (it < 0) coreStart else it + 1 }
                append(part, 0, coreStart)
                val core = part.substring(coreStart, coreEnd)
                append(renamedPermissionName(oldPackageName, newPackageName, core) ?: core)
                append(part, coreEnd, part.length)
                if (separator < 0) break
                append(';')
                start = separator + 1
            }
        }
    }

    /** Rewrites android:name on every permission tag that carries [oldPackageName]. */
    private fun renamePermissionNames(
        manifest: com.reandroid.arsc.chunk.xml.AndroidManifestBlock,
        oldPackageName: String,
        newPackageName: String,
    ) {
        if (oldPackageName.isBlank()) return
        val root = manifest.getManifestElement() ?: return
        // Provider authorities carry the package id too, and a second package may not declare
        // one that is already taken: INSTALL_FAILED_CONFLICTING_PROVIDER.
        // <provider> lives under <application>, not directly under <manifest>: looking at the
        // root alone found nothing, which is why the installer kept reporting the conflict.
        val application = manifest.getApplicationElement()
        val providers = application?.listElements("provider").orEmpty()
        providers.forEach { element ->
            val attributes = element.getAttributes()
            while (attributes.hasNext()) {
                val attribute = attributes.next()
                if (!attribute.getName().equals("authorities", ignoreCase = true)) continue
                val value = attribute.getValueAsString() ?: continue
                val renamed = renameProviderAuthorities(oldPackageName, newPackageName, value)
                if (renamed != value) attribute.setValueAsString(renamed)
            }
        }
        PERMISSION_TAGS.forEach { tag ->
            root.getElements(tag).forEach { element ->
                val attributes = element.getAttributes()
                while (attributes.hasNext()) {
                    val attribute = attributes.next()
                    if (!attribute.getName().equals("name", ignoreCase = true)) continue
                    val value = attribute.getValueAsString() ?: continue
                    val renamed = renamedPermissionName(oldPackageName, newPackageName, value) ?: continue
                    attribute.setValueAsString(renamed)
                }
            }
        }
    }
}
