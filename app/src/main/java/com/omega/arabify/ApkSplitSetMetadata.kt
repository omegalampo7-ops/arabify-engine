package com.omega.arabify

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.value.ValueType
import java.io.File
import java.util.Locale

/**
 * Reads and validates the identity graph of a base APK plus its split members.
 *
 * PackageManager.getPackageArchiveInfo is a base-APK parser. It cannot be used
 * as the only gate for a split set, so this reader opens each ZIP through
 * ARSCLib's file-backed ArchiveFile and parses only its binary manifest.
 */
internal data class ApkSplitSetIdentity(
    val packageName: String,
    val longVersionCode: Long,
    val splitName: String?,
    val isFeatureSplit: Boolean,
    val usesSplitName: String?,
    val configForSplit: String?,
    val isSplitRequired: Boolean = false,
    val requiredSplitTypes: Set<String> = emptySet(),
    val splitTypes: Set<String> = emptySet()
)

internal object ApkSplitSetMetadata {

    private const val MAX_MEMBERS = 64
    private const val MAX_SPLIT_TYPES = 64
    private const val MAX_SPLIT_TYPE_LENGTH = 223
    private const val MAX_SPLIT_TYPE_LIST_CHARS = 16 * 1024

    fun read(apk: File): ApkSplitSetIdentity {
        require(apk.isFile) { "ملف APK غير موجود: ${apk.name}" }
        val module = try {
            ApkModule.loadApkFile(apk)
        } catch (error: Exception) {
            throw IllegalArgumentException("تعذر فتح APK لقراءة AndroidManifest: ${apk.name}", error)
        }

        return module.use { opened ->
            val manifest = opened.getAndroidManifest()
                ?: throw IllegalArgumentException("ملف APK لا يحتوي AndroidManifest صالحًا: ${apk.name}")
            val root = manifest.getDocumentElement()
            require(root.getName() == "manifest") {
                "عنصر AndroidManifest الجذر غير صالح: ${apk.name}"
            }

            val packageName = manifest.getPackageName()?.takeIf { it.isNotBlank() }
                ?: throw IllegalArgumentException("اسم الحزمة مفقود داخل ${apk.name}")
            val versionCode = manifest.getVersionCode()
                ?: throw IllegalArgumentException("versionCode مفقود داخل ${apk.name}")
            require(versionCode >= 0) { "versionCode سالب داخل ${apk.name}" }

            // Android longVersionCode = (versionCodeMajor << 32) | versionCode.
            // ARSCLib 1.4 exposes the ordinary versionCode; read the optional
            // major attribute directly so split members cannot differ silently.
            val majorAttribute = root.searchAttributeByName("versionCodeMajor")
            val majorCode = when (majorAttribute?.getValueType()) {
                null -> 0L
                ValueType.DEC, ValueType.HEX -> majorAttribute.getData().toLong()
                else -> throw IllegalArgumentException("versionCodeMajor ليس عددًا صحيحًا داخل ${apk.name}")
            }
            require(majorCode in 0..Int.MAX_VALUE.toLong()) {
                "versionCodeMajor خارج النطاق المدعوم داخل ${apk.name}"
            }
            val longVersionCode = (majorCode shl 32) or (versionCode.toLong() and 0xffff_ffffL)

            val splitName = if (manifest.isSplit()) {
                manifest.getSplit()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("ملف Split بلا اسم split صالح: ${apk.name}")
            } else {
                null
            }

            val featureAttribute = root.searchAttributeByName("isFeatureSplit")
            val isFeatureSplit = when (featureAttribute?.getValueType()) {
                null -> false
                ValueType.BOOLEAN -> featureAttribute.getValueAsBoolean()
                else -> throw IllegalArgumentException("isFeatureSplit ليس قيمة Boolean داخل ${apk.name}")
            }

            val configForSplit = readOptionalStringAttribute(root, "configForSplit", apk.name)
            val isSplitRequired = readOptionalBooleanAttribute(root, "isSplitRequired", apk.name)
            val requiredSplitTypes = readOptionalSplitTypesAttribute(root, "requiredSplitTypes", apk.name)
            val splitTypes = readOptionalSplitTypesAttribute(root, "splitTypes", apk.name)
            val usesSplitElements = root.getElements("uses-split")
            val usesSplitNames = mutableListOf<String>()
            while (usesSplitElements.hasNext()) {
                val element = usesSplitElements.next()
                val dependency = element.searchAttributeByName("name")
                    ?: throw IllegalArgumentException("وسم uses-split بلا android:name داخل ${apk.name}")
                require(dependency.getValueType() == ValueType.STRING) {
                    "قيمة uses-split ليست نصًا داخل ${apk.name}"
                }
                val dependencyName = dependency.getValueAsString()?.takeIf { it.isNotBlank() }
                    ?: throw IllegalArgumentException("اسم اعتماد uses-split فارغ داخل ${apk.name}")
                usesSplitNames += dependencyName
            }
            require(usesSplitNames.size <= 1) {
                "يحتوي ${apk.name} على أكثر من uses-split؛ هذا غير مدعوم بأمان."
            }

            ApkSplitSetIdentity(
                packageName = packageName,
                longVersionCode = longVersionCode,
                splitName = splitName,
                isFeatureSplit = isFeatureSplit,
                usesSplitName = usesSplitNames.singleOrNull(),
                configForSplit = configForSplit,
                isSplitRequired = isSplitRequired,
                requiredSplitTypes = requiredSplitTypes,
                splitTypes = splitTypes
            )
        }
    }

    /**
     * Mirrors Android's split dependency rules before a PackageInstaller session
     * is created: one base, consistent package/version, unique split names,
     * feature dependencies present, and config splits attached to feature splits.
     */
    fun validate(members: List<ApkSplitSetIdentity>, expectedPackageName: String) {
        require(members.size in 1..MAX_MEMBERS) { "عدد أعضاء مجموعة APK غير صالح." }
        require(expectedPackageName.isNotBlank()) { "اسم الحزمة المتوقع فارغ." }

        val base = members.first()
        require(base.packageName == expectedPackageName) {
            "اسم الحزمة داخل base.apk لا يطابق بيانات النسخة الاحتياطية."
        }
        require(base.splitName == null) { "أول ملف في مجموعة APK يجب أن يكون base وليس Split." }
        require(!base.isFeatureSplit && base.usesSplitName == null && base.configForSplit == null) {
            "يحتوي base.apk على بيانات اعتماد Split غير صالحة."
        }
        require(base.longVersionCode >= 0L) { "longVersionCode الأساسي غير صالح." }

        val splits = members.drop(1)
        val splitNames = splits.map { member ->
            val name = member.splitName
                ?: throw IllegalArgumentException("أحد ملفات المجموعة ليس base ولا يحمل split name.")
            require(isSafeSplitName(name)) { "اسم Split غير آمن: $name" }
            require(!name.equals("base", ignoreCase = true)) { "لا يجوز تسمية Split باسم base." }
            name
        }
        val foldedNames = splitNames.map { it.lowercase(Locale.ROOT) }
        require(foldedNames.distinct().size == splitNames.size) {
            "توجد أسماء Split مكررة أو متصادمة باختلاف حالة الأحرف."
        }

        splits.forEach { member ->
            require(member.packageName == base.packageName) {
                "اسم الحزمة غير متطابق بين base.apk وأحد ملفات Split."
            }
            require(member.longVersionCode == base.longVersionCode) {
                "versionCode غير متطابق بين base.apk وأحد ملفات Split."
            }
        }

        // Android's PackageInstaller aggregates requiredSplitTypes and splitTypes
        // from every staged member. A set that advertises a requirement but omits
        // its matching ABI/density/language split is not a complete install set.
        val requiredTypes = members.flatMap { it.requiredSplitTypes }.toSet()
        val offeredTypes = members.flatMap { it.splitTypes }.toSet()
        if (base.isSplitRequired || requiredTypes.isNotEmpty()) {
            require(splits.isNotEmpty()) {
                "هذه الحزمة تتطلب ملفات Split إضافية، لكن المجموعة تحتوي على base.apk فقط."
            }
            val missingTypes = requiredTypes - offeredTypes
            require(missingTypes.isEmpty()) {
                "مجموعة APK تفتقد أنواع Split المطلوبة: ${missingTypes.sorted().joinToString(", ")}"
            }
        }

        val featureSplits = splits.filter { it.isFeatureSplit }
        val featuresByName = featureSplits.associateBy { it.splitName!! }

        splits.forEach { member ->
            val name = member.splitName!!
            if (member.isFeatureSplit) {
                require(member.configForSplit == null) {
                    "Feature Split لا يجوز أن يعلن configForSplit: $name"
                }
                member.usesSplitName?.let { dependency ->
                    require(isSafeSplitName(dependency)) { "اسم اعتماد Split غير آمن: $dependency" }
                    require(dependency != name && dependency in featuresByName) {
                        "يعتمد Feature Split $name على Feature غير موجود أو غير صالح: $dependency"
                    }
                }
            } else {
                member.configForSplit?.let { target ->
                    require(isSafeSplitName(target) && target in featuresByName) {
                        "Config Split $name يستهدف Feature غير موجود داخل المجموعة: $target"
                    }
                }
            }
        }

        // A chain of feature dependencies must terminate at the base. Reject
        // cycles here instead of letting PackageInstaller fail later.
        featuresByName.keys.forEach { start ->
            val visited = HashSet<String>()
            var current: String? = start
            while (current != null) {
                require(visited.add(current)) {
                    "توجد دورة اعتماد بين Feature Splits تبدأ من $start."
                }
                current = featuresByName[current]?.usesSplitName
            }
        }
    }

    private fun readOptionalBooleanAttribute(
        root: com.reandroid.arsc.chunk.xml.ResXmlElement,
        attributeName: String,
        apkName: String
    ): Boolean {
        val attribute = root.searchAttributeByName(attributeName) ?: return false
        require(attribute.getValueType() == ValueType.BOOLEAN) {
            "$attributeName ليس قيمة Boolean داخل $apkName"
        }
        return attribute.getValueAsBoolean()
    }

    private fun readOptionalSplitTypesAttribute(
        root: com.reandroid.arsc.chunk.xml.ResXmlElement,
        attributeName: String,
        apkName: String
    ): Set<String> {
        val attribute = root.searchAttributeByName(attributeName) ?: return emptySet()
        require(attribute.getValueType() == ValueType.STRING) {
            "$attributeName ليس نصًا داخل $apkName"
        }
        val value = attribute.getValueAsString()
            ?: throw IllegalArgumentException("$attributeName بلا قيمة داخل $apkName")
        return parseSplitTypeList(value, attributeName, apkName)
    }

    /** Mirrors Android's comma-separated split type validation, with bounded input. */
    internal fun parseSplitTypeList(value: String, attributeName: String, apkName: String): Set<String> {
        if (value.isEmpty()) return emptySet()
        require(value.length <= MAX_SPLIT_TYPE_LIST_CHARS) {
            "$attributeName أطول من الحد المسموح داخل $apkName"
        }
        require(!value.startsWith(',') && !value.endsWith(',') && !value.contains(",,")) {
            "$attributeName يحتوي عنصرًا فارغًا داخل $apkName"
        }
        val tokens = value.split(',')
        require(tokens.size in 1..MAX_SPLIT_TYPES) {
            "$attributeName يحتوي عدد أنواع Split غير مدعوم داخل $apkName"
        }
        val names = tokens.map { it.trim() }
        require(names.all(::isValidSplitTypeName)) {
            "$attributeName يحتوي اسم نوع Split غير صالح داخل $apkName"
        }
        return names.toSet()
    }

    private fun isValidSplitTypeName(value: String): Boolean {
        if (value.isEmpty() || value.length > MAX_SPLIT_TYPE_LENGTH || value == "." || value == "..") {
            return false
        }
        var front = true
        for (character in value) {
            if (character in 'a'..'z' || character in 'A'..'Z') {
                front = false
                continue
            }
            if (!front && (character in '0'..'9' || character == '_')) continue
            if (character == '.') {
                front = true
                continue
            }
            return false
        }
        return true
    }

    private fun readOptionalStringAttribute(
        root: com.reandroid.arsc.chunk.xml.ResXmlElement,
        attributeName: String,
        apkName: String
    ): String? {
        val attribute = root.searchAttributeByName(attributeName) ?: return null
        require(attribute.getValueType() == ValueType.STRING) {
            "$attributeName ليس نصًا داخل $apkName"
        }
        return attribute.getValueAsString()?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("$attributeName فارغ داخل $apkName")
    }

    private fun isSafeSplitName(value: String): Boolean =
        value.length in 1..128 &&
            value.first().let { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' } &&
            value.all {
                it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' ||
                    it == '_' || it == '.' || it == '-'
            }
}
