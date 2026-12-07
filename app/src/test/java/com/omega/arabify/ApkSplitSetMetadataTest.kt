package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ApkSplitSetMetadataTest {

    private val packageName = "com.omega.arabify.fixture"
    private val versionCode = 0x0000_0002_0000_0007L

    private fun base(
        packageName: String = this.packageName,
        version: Long = versionCode,
        splitName: String? = null,
        isFeatureSplit: Boolean = false,
        usesSplitName: String? = null,
        configForSplit: String? = null,
        isSplitRequired: Boolean = false,
        requiredSplitTypes: Set<String> = emptySet(),
        splitTypes: Set<String> = emptySet()
    ) = ApkSplitSetIdentity(
        packageName, version, splitName, isFeatureSplit, usesSplitName, configForSplit,
        isSplitRequired, requiredSplitTypes, splitTypes
    )

    private fun feature(
        name: String,
        dependency: String? = null,
        version: Long = versionCode,
        requiredSplitTypes: Set<String> = emptySet(),
        splitTypes: Set<String> = emptySet()
    ) = ApkSplitSetIdentity(packageName, version, name, true, dependency, null, false, requiredSplitTypes, splitTypes)

    private fun config(
        name: String,
        target: String? = null,
        version: Long = versionCode,
        requiredSplitTypes: Set<String> = emptySet(),
        splitTypes: Set<String> = emptySet()
    ) = ApkSplitSetIdentity(packageName, version, name, false, null, target, false, requiredSplitTypes, splitTypes)

    private fun assertRejected(block: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { block() }
    }

    @Test
    fun acceptsBaseOnlyAndConfigForBase() {
        ApkSplitSetMetadata.validate(listOf(base()), packageName)
        ApkSplitSetMetadata.validate(listOf(base(), config("config.arm64_v8a")), packageName)
    }

    @Test
    fun acceptsFeatureDependencyChainAndConfigTarget() {
        ApkSplitSetMetadata.validate(
            listOf(
                base(),
                feature("feature_core"),
                feature("feature_extra", dependency = "feature_core"),
                config("config.en", target = "feature_core")
            ),
            packageName
        )
    }

    @Test
    fun acceptsRequiredSplitTypesOfferedAcrossMembers() {
        ApkSplitSetMetadata.validate(
            listOf(
                base(requiredSplitTypes = setOf("abi", "density", "language")),
                config("config.arm64", splitTypes = setOf("abi")),
                config("config.mdpi", splitTypes = setOf("density")),
                config("config.en", splitTypes = setOf("language"))
            ),
            packageName
        )
    }

    @Test
    fun rejectsMissingRequiredSplitType() {
        assertRejected {
            ApkSplitSetMetadata.validate(
                listOf(
                    base(requiredSplitTypes = setOf("abi", "density", "language")),
                    config("config.arm64", splitTypes = setOf("abi")),
                    config("config.en", splitTypes = setOf("language"))
                ),
                packageName
            )
        }
    }

    @Test
    fun rejectsLegacySplitRequiredWithoutAnySplit() {
        assertRejected { ApkSplitSetMetadata.validate(listOf(base(isSplitRequired = true)), packageName) }
    }

    @Test
    fun acceptsLegacySplitRequiredWhenAtLeastOneSplitExists() {
        ApkSplitSetMetadata.validate(listOf(base(isSplitRequired = true), config("config.arm64")), packageName)
    }

    @Test
    fun parsesCommaSeparatedSplitTypesWithWhitespace() {
        assertEquals(
            setOf("abi", "density", "language"),
            ApkSplitSetMetadata.parseSplitTypeList(" abi, density ,language ", "splitTypes", "fixture.apk")
        )
    }

    @Test
    fun rejectsMalformedSplitTypeNamesAndEmptyTokens() {
        listOf("abi,,density", "abi,", ",density", "9density", "bad-name", "../escape", " ", ".").forEach { value ->
            assertRejected {
                ApkSplitSetMetadata.parseSplitTypeList(value, "splitTypes", "fixture.apk")
            }
        }
    }

    @Test
    fun rejectsExcessiveSplitTypeCount() {
        val value = (0 until 65).joinToString(",") { "type$it" }
        assertRejected {
            ApkSplitSetMetadata.parseSplitTypeList(value, "splitTypes", "fixture.apk")
        }
    }

    @Test
    fun rejectsWrongBasePackage() {
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(packageName = "com.example.other")), packageName)
        }
    }

    @Test
    fun rejectsSplitPackageMismatch() {
        val wrong = config("config.en").copy(packageName = "com.example.other")
        assertRejected { ApkSplitSetMetadata.validate(listOf(base(), wrong), packageName) }
    }

    @Test
    fun rejectsSplitVersionMismatch() {
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(), config("config.en", version = versionCode + 1)), packageName)
        }
    }

    @Test
    fun rejectsVersionCodeMajorMismatch() {
        val otherMajor = versionCode xor (1L shl 32)
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(), config("config.en", version = otherMajor)), packageName)
        }
    }

    @Test
    fun rejectsBaseThatDeclaresSplitMetadata() {
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(splitName = "unexpected")), packageName)
        }
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(isFeatureSplit = true)), packageName)
        }
    }

    @Test
    fun rejectsSplitWithoutSplitName() {
        val missing = base().copy(isFeatureSplit = false)
        assertRejected { ApkSplitSetMetadata.validate(listOf(base(), missing), packageName) }
    }

    @Test
    fun rejectsDuplicateSplitNamesIgnoringCase() {
        assertRejected {
            ApkSplitSetMetadata.validate(
                listOf(base(), config("config.en"), config("CONFIG.EN")),
                packageName
            )
        }
    }

    @Test
    fun rejectsMissingFeatureDependency() {
        assertRejected {
            ApkSplitSetMetadata.validate(
                listOf(base(), feature("feature_extra", dependency = "feature_missing")),
                packageName
            )
        }
    }

    @Test
    fun rejectsFeatureDependencyCycle() {
        assertRejected {
            ApkSplitSetMetadata.validate(
                listOf(
                    base(),
                    feature("feature_a", dependency = "feature_b"),
                    feature("feature_b", dependency = "feature_a")
                ),
                packageName
            )
        }
    }

    @Test
    fun rejectsConfigTargetThatIsMissingOrNotAFeature() {
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(), config("config.en", target = "missing")), packageName)
        }
        assertRejected {
            ApkSplitSetMetadata.validate(
                listOf(base(), config("config.one"), config("config.two", target = "config.one")),
                packageName
            )
        }
    }

    @Test
    fun rejectsFeatureSplitWithConfigTarget() {
        val invalidFeature = feature("feature_core").copy(configForSplit = "feature_other")
        assertRejected { ApkSplitSetMetadata.validate(listOf(base(), invalidFeature), packageName) }
    }

    @Test
    fun rejectsUnsafeSplitNames() {
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(), config("../escape")), packageName)
        }
        assertRejected {
            ApkSplitSetMetadata.validate(listOf(base(), config("config bad")), packageName)
        }
    }
}
