package com.omega.arabify

import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test

class UnityTmpStaticApkLocalizerTest {
    private val amiri get() = File("src/main/assets/fonts/catalog/amiri-regular.ttf").readBytes()

    private fun runOn(env: String, expectedAssets: Int) {
        val path = System.getenv(env)
        assumeTrue("$env not set", path != null)
        val input = File(path!!)
        val dir = createTempDir("tmpstaticapk")
        try {
            val out = File(dir, "out.apk")
            val report = UnityTmpStaticApkLocalizer.tryPatchApk(input, out, File(dir, "work"), amiri)
            assertNotNull("$env: stage must patch", report)
            assertEquals(expectedAssets, report!!.assetsPatched)
            assertEquals(0, report.assetsRefused)
            assertEquals(125, report.glyphsAddedPerAsset)
            // every entry but data.unity3d (and old signatures) is byte-identical
            ZipFile(input).use { a -> ZipFile(out).use { b ->
                val bNames = b.entries().asSequence().map { it.name }.toSet()
                var compared = 0
                a.entries().asSequence().forEach { e ->
                    val upper = e.name.uppercase()
                    if (upper.startsWith("META-INF/") || e.name == "assets/bin/Data/data.unity3d") return@forEach
                    assertTrue("missing ${e.name}", e.name in bNames)
                    if (e.isDirectory) return@forEach
                    assertTrue(
                        "changed ${e.name}",
                        a.getInputStream(e).use { it.readBytes() }.contentEquals(b.getInputStream(b.getEntry(e.name)).use { it.readBytes() }),
                    )
                    compared++
                }
                assertTrue(compared > 0)
                assertTrue(b.getEntry("assets/bin/Data/data.unity3d").size > a.getEntry("assets/bin/Data/data.unity3d").size)
            } }
            println("APKSTAGE $env patched=${report.assetsPatched} size ${input.length()} -> ${out.length()}")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun neonDropApkGetsAllFiveStaticAssetsPatched() = runOn("ARABIFY_NEONDROP_APK", 5)

    @Test fun flappyBappyApkGetsItsStaticAssetPatched() = runOn("ARABIFY_FLAPPYBAPPY_APK", 1)

    @Test
    fun nonUnityOrMissingInputReturnsNullWithoutTouchingOutput() {
        val dir = createTempDir("tmpstaticnull")
        try {
            val out = File(dir, "out.apk")
            assertNull(UnityTmpStaticApkLocalizer.tryPatchApk(File(dir, "nope.apk"), out, File(dir, "w"), amiri))
            assertTrue(!out.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
    private fun limits(
        maxEntries: Int = 32,
        maxSingleEntryBytes: Long = 1_024L,
        maxTotalBytes: Long = 4_096L,
    ) = UnityTmpStaticApkLocalizer.RebuildLimits(
        maxEntries = maxEntries,
        maxSingleEntryBytes = maxSingleEntryBytes,
        maxTotalBytes = maxTotalBytes,
        reserveBytes = 0L,
    )

    private fun writeZip(file: File, entries: List<Pair<String, ByteArray>>) {
        ZipOutputStream(file.outputStream().buffered()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
    }

    private fun indexOf(bytes: ByteArray, needle: ByteArray): Int {
        for (start in 0..bytes.size - needle.size) {
            if (needle.indices.all { bytes[start + it] == needle[it] }) return start
        }
        return -1
    }

    @Test
    fun rebuildIsBoundedAndOnlyReplacesTheRequestedEntry() {
        val dir = createTempDir("tmpstaticrebuild")
        try {
            val input = File(dir, "input.apk")
            val output = File(dir, "output.apk")
            val replacement = File(dir, "bundle-ar")
            val stable = "unchanged-unity-resource".toByteArray()
            writeZip(input, listOf(
                "assets/bin/Data/data.unity3d" to "old-bundle".toByteArray(),
                "assets/bin/Data/resources.assets" to stable,
                "classes.dex" to byteArrayOf(1, 2, 3),
                "META-INF/MANIFEST.MF" to "old signature".toByteArray(),
            ))
            replacement.writeBytes("new-arabic-bundle".toByteArray())

            ZipFile(input).use { zip ->
                UnityTmpStaticApkLocalizer.rebuildApk(
                    zip, input, output,
                    mapOf("assets/bin/Data/data.unity3d" to replacement),
                    limits(),
                )
            }

            ZipFile(output).use { zip ->
                assertNull(zip.getEntry("META-INF/MANIFEST.MF"))
                assertArrayEquals(replacement.readBytes(),
                    zip.getInputStream(zip.getEntry("assets/bin/Data/data.unity3d")).use { it.readBytes() })
                assertArrayEquals(stable,
                    zip.getInputStream(zip.getEntry("assets/bin/Data/resources.assets")).use { it.readBytes() })
                assertArrayEquals(byteArrayOf(1, 2, 3),
                    zip.getInputStream(zip.getEntry("classes.dex")).use { it.readBytes() })
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rebuildRefusesBeforeCreatingOutputWhenTheProbeReportsNoRoom() {
        val dir = createTempDir("tmpstaticnospace")
        try {
            val input = File(dir, "input.apk")
            val output = File(dir, "output.apk")
            val replacement = File(dir, "bundle-ar")
            writeZip(input, listOf("assets/bin/Data/data.unity3d" to "old-bundle".toByteArray()))
            replacement.writeBytes("new-arabic-bundle".toByteArray())

            val asked = mutableListOf<File>()
            try {
                ZipFile(input).use { zip ->
                    UnityTmpStaticApkLocalizer.rebuildApk(
                        zip, input, output,
                        mapOf("assets/bin/Data/data.unity3d" to replacement),
                        limits(),
                        spaceProbe = { where -> asked += where; 1L },
                    )
                }
                fail("Expected a refusal when the platform reports no free space")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().contains("المساحة"))
            }
            assertTrue("the supplied probe must be the one asked", asked.isNotEmpty())
            assertFalse("a refused rebuild must not create its output", output.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun archivePreflightRejectsDuplicateNamesTraversalAndEntryCountOverflow() {
        val duplicate = listOf(ZipEntry("assets/a").apply { size = 1L }, ZipEntry("assets/a").apply { size = 1L })
        assertTrue(runCatching {
            UnityTmpStaticApkLocalizer.validateArchiveEntries(duplicate, emptyMap(), limits())
        }.isFailure)

        val traversal = listOf(ZipEntry("../outside").apply { size = 1L })
        assertTrue(runCatching {
            UnityTmpStaticApkLocalizer.validateArchiveEntries(traversal, emptyMap(), limits())
        }.isFailure)

        val tooMany = listOf(
            ZipEntry("one").apply { size = 1L },
            ZipEntry("two").apply { size = 1L },
        )
        assertTrue(runCatching {
            UnityTmpStaticApkLocalizer.validateArchiveEntries(tooMany, emptyMap(), limits(maxEntries = 1))
        }.isFailure)
    }

    @Test
    fun archivePreflightRejectsPerEntryAndAggregateExpansionLimits() {
        val tooLarge = listOf(ZipEntry("large").apply { size = 65L })
        assertTrue(runCatching {
            UnityTmpStaticApkLocalizer.validateArchiveEntries(
                tooLarge, emptyMap(), limits(maxSingleEntryBytes = 64L),
            )
        }.isFailure)

        val aggregate = listOf(
            ZipEntry("one").apply { size = 40L },
            ZipEntry("two").apply { size = 40L },
        )
        assertTrue(runCatching {
            UnityTmpStaticApkLocalizer.validateArchiveEntries(
                aggregate, emptyMap(), limits(maxSingleEntryBytes = 64L, maxTotalBytes = 64L),
            )
        }.isFailure)
    }

    @Test
    fun rebuildRejectsActualInflatedBytesAboveTheLimitEvenWhenZipDirectoryLies() {
        val dir = createTempDir("tmpstaticzipbomb")
        try {
            val input = File(dir, "lying.apk")
            val output = File(dir, "existing-output.apk")
            writeZip(input, listOf(
                "assets/bin/Data/resources.assets" to ByteArray(8_192) { 0x41 },
            ))
            val bytes = input.readBytes()
            val centralDirectory = indexOf(bytes, byteArrayOf(0x50, 0x4b, 0x01, 0x02))
            assertTrue("central directory signature missing", centralDirectory >= 0)
            // ZIP central-directory uncompressed-size field is at signature + 24.
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(centralDirectory + 24, 1)
            input.writeBytes(bytes)
            output.writeText("preserve-existing-output")

            val failure = runCatching {
                ZipFile(input).use { zip ->
                    assertEquals(1L, zip.getEntry("assets/bin/Data/resources.assets").size)
                    UnityTmpStaticApkLocalizer.rebuildApk(
                        zip, input, output, emptyMap(),
                        limits(maxSingleEntryBytes = 64L, maxTotalBytes = 128L),
                    )
                }
            }
            assertTrue("actual inflated bytes must exceed the copy budget", failure.isFailure)
            assertEquals("preserve-existing-output", output.readText())
            assertTrue(dir.listFiles()!!.none { it.name.startsWith(".arabify-tmpstatic-") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun addedEntryCopyRejectsActualOverflowAndDeclaredSizeMismatch() {
        val overflowOutput = ByteArrayOutputStream()
        val overflow = runCatching {
            UnityTmpStaticApkLocalizer.copyBoundedAddition(
                ByteArrayInputStream(ByteArray(65) { 0x41 }),
                overflowOutput,
                expectedBytes = 1L,
                maxBytes = 64L,
            )
        }
        assertTrue("actual bytes above the budget must be rejected", overflow.isFailure)
        assertEquals("the over-budget chunk must not be written", 0, overflowOutput.size())

        val truncatedOutput = ByteArrayOutputStream()
        val truncated = runCatching {
            UnityTmpStaticApkLocalizer.copyBoundedAddition(
                ByteArrayInputStream(ByteArray(10) { 0x42 }),
                truncatedOutput,
                expectedBytes = 11L,
                maxBytes = 64L,
            )
        }
        assertTrue("fewer bytes than declared must be rejected", truncated.isFailure)
        assertEquals(10, truncatedOutput.size())
    }

    @Test
    fun oversizedAddedEntryIsRejectedBeforeReplacingExistingOutput() {
        val dir = createTempDir("tmpstaticadditionbudget")
        try {
            val input = File(dir, "input.apk")
            val output = File(dir, "existing-output.apk")
            val addition = File(dir, "addition.bin").apply { writeBytes(ByteArray(65) { 0x43 }) }
            writeZip(input, listOf("classes.dex" to byteArrayOf(1, 2, 3)))
            output.writeText("keep-existing-output")

            val failure = runCatching {
                ZipFile(input).use { zip ->
                    UnityTmpStaticApkLocalizer.rebuildApk(
                        zip,
                        input,
                        output,
                        replacements = emptyMap(),
                        limits = limits(maxSingleEntryBytes = 64L, maxTotalBytes = 128L),
                        additions = mapOf("assets/new.bin" to addition),
                    )
                }
            }
            assertTrue("oversized additions must fail preflight", failure.isFailure)
            assertEquals("keep-existing-output", output.readText())
            assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith(".arabify-tmpstatic-") })
        } finally {
            dir.deleteRecursively()
        }
    }

}
