package com.omega.arabify

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UnityFsBundleRewriterTest {

 private fun be32(v: Long) = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v.toInt()).array()
 private fun be64(v: Long) = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(v).array()

 private val compressor = net.jpountz.lz4.LZ4Factory.fastestInstance().fastCompressor()

 private fun lz4(raw: ByteArray): ByteArray {
  val max = compressor.maxCompressedLength(raw.size)
  val buffer = ByteArray(max)
  val written = compressor.compress(raw, 0, raw.size, buffer, 0, max)
  return buffer.copyOf(written)
 }

 private data class FixtureNode(val path: String, val flags: Long, val data: ByteArray)

 /** Builds a minimal UnityFS bundle with LZ4 block info and raw/LZ4 storage blocks. */
 private fun buildBundle(
  nodes: List<FixtureNode>,
  infoCodecFlags: Long = 0x2L,
  formatVersion: Int = 7,
  engineVersion: String = "2019.4.40f1",
  blocksInfoAtEnd: Boolean = false,
  padDataStart: Boolean = false,
  nodeOffsets: List<Long>? = null
 ): File {
  require(nodeOffsets == null || nodeOffsets.size == nodes.size)
  val stream = ByteArrayOutputStream()
  nodes.forEach { stream.write(it.data) }
  val streamBytes = stream.toByteArray()

  // Two storage blocks: first raw, second LZ4-compressed.
  val split = streamBytes.size / 2
  val chunk1 = streamBytes.copyOfRange(0, split)
  val chunk2 = streamBytes.copyOfRange(split, streamBytes.size)
  val chunk2Compressed = lz4(chunk2)
  val blocks = listOf(
   Triple(chunk1.size.toLong(), chunk1.size.toLong(), 0),
   Triple(chunk2.size.toLong(), chunk2Compressed.size.toLong(), 2)
  )

  val info = ByteArrayOutputStream()
  // Hash slot is a cache hint the parser never validates; any 16 bytes work.
  info.write(MessageDigest.getInstance("SHA-256").digest(streamBytes).copyOf(16))
  info.write(be32(blocks.size.toLong()))
  blocks.forEach { (uncompressed, compressed, flags) ->
   info.write(be32(uncompressed))
   info.write(be32(compressed))
   info.write(ByteBuffer.allocate(2).order(ByteOrder.BIG_ENDIAN).putShort(flags.toShort()).array())
  }
  info.write(be32(nodes.size.toLong()))
  var offset = 0L
  nodes.forEachIndexed { index, node ->
   info.write(be64(nodeOffsets?.get(index) ?: offset))
   info.write(be64(node.data.size.toLong()))
   info.write(be32(node.flags))
   info.write(node.path.toByteArray(Charsets.UTF_8))
   info.write(0)
   offset += node.data.size
  }
  val infoBytes = info.toByteArray()
  val compressedInfo = when (infoCodecFlags) {
   0x1L -> lzmaUnityBlockInfo(infoBytes)
   0x2L -> lz4(infoBytes)
   else -> infoBytes
  }

  val header = ByteArrayOutputStream()
  header.write("UnityFS".toByteArray(Charsets.US_ASCII))
  header.write(0)
  header.write(be32(formatVersion.toLong()))
  header.write("5.x".toByteArray(Charsets.US_ASCII))
  header.write(0)
  header.write(engineVersion.toByteArray(Charsets.US_ASCII))
  header.write(0)
  val headerSize = header.size() + 20

  val dataRegion = ByteArrayOutputStream()
  dataRegion.write(chunk1)
  dataRegion.write(chunk2Compressed)

  val alignedHeaderEnd = if (formatVersion >= 7) (headerSize + 15) / 16 * 16 else headerSize
  val afterInfo = if (blocksInfoAtEnd) alignedHeaderEnd else alignedHeaderEnd + compressedInfo.size
  val dataStart = if (padDataStart) (afterInfo + 15) / 16 * 16 else afterInfo
  val flags = infoCodecFlags or
   (if (blocksInfoAtEnd) 0x80L else 0L) or
   (if (padDataStart) 0x200L else 0L)
  val infoOffset = if (blocksInfoAtEnd) dataStart + dataRegion.size() else alignedHeaderEnd
  val declaredSize = if (blocksInfoAtEnd) infoOffset + compressedInfo.size else dataStart + dataRegion.size()

  header.write(be64(declaredSize.toLong()))
  header.write(be32(compressedInfo.size.toLong()))
  header.write(be32(infoBytes.size.toLong()))
  header.write(be32(flags))
  repeat(alignedHeaderEnd - headerSize) { header.write(0) }

  val fileBytes = ByteArrayOutputStream()
  fileBytes.write(header.toByteArray())
  if (!blocksInfoAtEnd) fileBytes.write(compressedInfo)
  repeat((dataStart - fileBytes.size()).coerceAtLeast(0)) { fileBytes.write(0) }
  fileBytes.write(dataRegion.toByteArray())
  if (blocksInfoAtEnd) fileBytes.write(compressedInfo)

  val file = File.createTempFile("arabify-bundle", ".unity3d")
  file.writeBytes(fileBytes.toByteArray())
  return file
 }

 @Test fun rewriteNodeReplacesOnlyTargetAndDecodes() {
  val nodeA = FixtureNode("CAB-0123456789abcdef0123456789abcdef", 4,
   "FAKE-SERIALIZED-FILE-CONTENT-0123456789".toByteArray().let { base -> ByteArray(5000) { base[it % base.size] } })
  val nodeB = FixtureNode("resS", 0, ByteArray(3000) { (it % 251).toByte() })
  val bundle = buildBundle(listOf(nodeA, nodeB))
  val output = File.createTempFile("arabify-bundle-out", ".unity3d")

  val replacement = ByteArray(7000) { (it % 13).toByte() }
  val report = UnityFsBundleRewriter.rewriteNode(
   bundle, output, nodeA.path, replacement
  )
  assertEquals(nodeA.data.size.toLong(), report.oldNodeBytes)
  assertEquals(7000L, report.newNodeBytes)
  assertEquals(2000L, report.deltaBytes)
  assertEquals(1, report.shiftedNodeCount)

  val streamOut = ByteArrayOutputStream()
  val decoded = UnityFsBundleDecoder.decode(output, streamOut)
  assertTrue(decoded != null)
  val stream = streamOut.toByteArray()
  val decodedA = decoded!!.blockInfo.nodes.single { it.path == nodeA.path }
  assertEquals(7000L, decodedA.size)
  assertTrue(stream.copyOfRange(0, 7000).contentEquals(replacement))
  val decodedB = decoded.blockInfo.nodes.single { it.path == "resS" }
  assertEquals(7000L, decodedB.offset)
  assertTrue(stream.copyOfRange(7000, 7000 + 3000).contentEquals(nodeB.data))
  bundle.delete()
  output.delete()
 }

 @Test fun rewriteNodeWithShorterReplacement() {
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(4000) { 7 })
  val nodeB = FixtureNode("data", 0, ByteArray(1000) { 9 })
  val bundle = buildBundle(listOf(nodeA, nodeB))
  val output = File.createTempFile("arabify-bundle-out", ".unity3d")
  val replacement = ByteArray(1500) { 3 }
  val report = UnityFsBundleRewriter.rewriteNode(bundle, output, nodeA.path, replacement)
  assertEquals(-2500L, report.deltaBytes)
  val streamOut = ByteArrayOutputStream()
  val decoded = UnityFsBundleDecoder.decode(output, streamOut)
  assertTrue(decoded != null)
  val stream = streamOut.toByteArray()
  assertTrue(stream.copyOfRange(0, 1500).contentEquals(replacement))
  val decodedB = decoded!!.blockInfo.nodes.single { it.path == "data" }
  assertEquals(1500L, decodedB.offset)
  assertTrue(stream.copyOfRange(1500, 2500).contentEquals(nodeB.data))
  bundle.delete()
  output.delete()
 }

 @Test fun rewriteNodesReplacesSeveralMembersInOnePass() {
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(4000) { 7 })
  val nodeB = FixtureNode("resS", 0, ByteArray(3000) { (it % 251).toByte() })
  val nodeC = FixtureNode("CAB-bbbb", 4, ByteArray(2000) { 5 })
  val bundle = buildBundle(listOf(nodeA, nodeB, nodeC))
  val output = File.createTempFile("arabify-bundle-out", ".unity3d")

  // Grow the first member, shrink the third; the middle one stays put.
  val replacementA = File.createTempFile("arabify-node-a", ".bin")
  replacementA.writeBytes(ByteArray(6000) { (it % 13).toByte() })
  val replacementC = File.createTempFile("arabify-node-c", ".bin")
  replacementC.writeBytes(ByteArray(500) { 11 })

  val reports = UnityFsBundleRewriter.rewriteNodes(
   bundle, output, mapOf(nodeA.path to replacementA, nodeC.path to replacementC)
  )
  assertEquals(2, reports.size)
  val reportA = reports.single { it.nodePath == nodeA.path }
  assertEquals(4000L, reportA.oldNodeBytes)
  assertEquals(6000L, reportA.newNodeBytes)
  assertEquals(2000L, reportA.deltaBytes)
  val reportC = reports.single { it.nodePath == nodeC.path }
  assertEquals(-1500L, reportC.deltaBytes)

  val streamOut = ByteArrayOutputStream()
  val decoded = UnityFsBundleDecoder.decode(output, streamOut)
  assertTrue(decoded != null)
  val stream = streamOut.toByteArray()
  val nodes = decoded!!.blockInfo.nodes.associateBy { it.path }
  assertEquals(6000L, nodes.getValue(nodeA.path).size)
  assertEquals(0L, nodes.getValue(nodeA.path).offset)
  assertTrue(stream.copyOfRange(0, 6000).contentEquals(replacementA.readBytes()))
  assertEquals(3000L, nodes.getValue(nodeB.path).size)
  assertEquals(6000L, nodes.getValue(nodeB.path).offset)
  assertTrue(stream.copyOfRange(6000, 9000).contentEquals(nodeB.data))
  assertEquals(500L, nodes.getValue(nodeC.path).size)
  assertEquals(9000L, nodes.getValue(nodeC.path).offset)
  assertTrue(stream.copyOfRange(9000, 9500).contentEquals(replacementC.readBytes()))
  bundle.delete()
  output.delete()
  replacementA.delete()
  replacementC.delete()
 }

 @Test fun rewriteNodesFailsWhenAnyMemberIsMissing() {
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(100) { 1 })
  val bundle = buildBundle(listOf(nodeA))
  val output = File.createTempFile("arabify-bundle-out", ".unity3d")
  val replacement = File.createTempFile("arabify-node-a", ".bin")
  replacement.writeBytes(ByteArray(50) { 2 })
  assertThrows(IllegalStateException::class.java) {
   UnityFsBundleRewriter.rewriteNodes(
    bundle, output, mapOf(nodeA.path to replacement, "CAB-missing" to replacement)
   )
  }
  assertEquals(0L, output.length())
  bundle.delete()
  output.delete()
  replacement.delete()
 }

 @Test fun rewriteNodesRejectsAnEmptyReplacementFile() {
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(100) { 1 })
  val bundle = buildBundle(listOf(nodeA))
  val output = File.createTempFile("arabify-bundle-out", ".unity3d")
  val empty = File.createTempFile("arabify-node-empty", ".bin")
  assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNodes(bundle, output, mapOf(nodeA.path to empty))
  }
  bundle.delete()
  output.delete()
  empty.delete()
 }

 @Test fun rewriteUnknownNodeFailsAndKeepsOutputEmpty() {
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(100) { 1 })
  val bundle = buildBundle(listOf(nodeA))
  val output = File.createTempFile("arabify-bundle-out", ".unity3d")
  assertThrows(IllegalStateException::class.java) {
   UnityFsBundleRewriter.rewriteNode(bundle, output, "CAB-missing", ByteArray(10) { 2 })
  }
  assertEquals(0L, output.length())
  bundle.delete()
  output.delete()
 }

 private fun lzmaUnityBlockInfo(raw: ByteArray): ByteArray {
  // Unity layout: raw LZMA1 stream with only the 5-byte properties header.
  val alone = java.io.ByteArrayOutputStream()
  val out = org.tukaani.xz.LZMAOutputStream(alone, org.tukaani.xz.LZMA2Options(6), raw.size.toLong())
  out.write(raw)
  out.finish()
  val bytes = alone.toByteArray()
  val stripped = ByteArray(bytes.size - 8)
  System.arraycopy(bytes, 0, stripped, 0, 5)
  System.arraycopy(bytes, 13, stripped, 5, bytes.size - 13)
  return stripped
 }

 @Test fun lzmaBlockInfoBundleRewritesAndKeepsCodec() {
  // Real LZMA block info: the rewriter recompresses it with Unity's raw
  // LZMA1 layout and the strict decoder verifies the result end to end.
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(1000) { 1 })
  val nodeB = FixtureNode("CAB-bbbb", 4, ByteArray(500) { 2 })
  val bundle = buildBundle(listOf(nodeA, nodeB), infoCodecFlags = 0x1L)
  val output = File.createTempFile("arabify-bundle-lzma-out", ".unity3d")
  val replacement = ByteArray(1200) { 3 }

  val report = UnityFsBundleRewriter.rewriteNode(bundle, output, "CAB-aaaa", replacement)

  assertEquals(replacement.size.toLong(), report.newNodeBytes)
  assertEquals(1000L, report.oldNodeBytes)
  // Header flags keep codec 1 (LZMA) in the low 6 bits of the flags field.
  val flagsPos = "UnityFS".length + 1 + 4 + "5.x".length + 1 + "2019.4.40f1".length + 1 + 8 + 4 + 4
  assertEquals(1, output.readBytes()[flagsPos + 3].toInt() and 0x3F)
  bundle.delete()
  output.delete()
 }

 @Test fun corruptLzmaBlockInfoIsRefusedAtDecodeTime() {
  // Header flags codec 1 (LZMA) for the block info but the payload is not
  // LZMA data: the decoder must fail cleanly, never guess.
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(100) { 1 })
  val bundle = buildBundle(listOf(nodeA), infoCodecFlags = 0x0L)
  val file = File.createTempFile("arabify-bundle-lzma", ".unity3d")
  val headerTail = bundle.readBytes()
  val flagsPos = "UnityFS".length + 1 + 4 + "5.x".length + 1 + "2019.4.40f1".length + 1 + 8 + 4 + 4
  headerTail[flagsPos + 3] = 1
  file.writeBytes(headerTail)
  assertThrows(IllegalStateException::class.java) {
   UnityFsBundleRewriter.rewriteNode(file, File.createTempFile("out", ".unity3d"), "CAB-aaaa", ByteArray(10) { 2 })
  }
  bundle.delete()
  file.delete()
 }

 @Test fun rewriteBlockInfoAtEndPreservesRequiredStartPadding() {
  val nodeA = FixtureNode("CAB-end-info", 4, ByteArray(3000) { (it % 31).toByte() })
  val nodeB = FixtureNode("resources.assets", 0, ByteArray(1700) { (it % 47).toByte() })
  // Version 6 with a 2020.3 engine revision leaves the header unaligned;
  // the 0x200 flag therefore requires explicit padding before storage data.
  val bundle = buildBundle(
   listOf(nodeA, nodeB),
   formatVersion = 6,
   engineVersion = "2020.3.35f1",
   blocksInfoAtEnd = true,
   padDataStart = true
  )
  val output = File.createTempFile("arabify-end-info-out", ".unity3d")
  val replacement = ByteArray(2300) { (it % 19).toByte() }

  val report = UnityFsBundleRewriter.rewriteNode(bundle, output, nodeA.path, replacement)

  assertEquals(1, report.shiftedNodeCount)
  val streamOut = ByteArrayOutputStream()
  val decoded = UnityFsBundleDecoder.decode(output, streamOut)
  assertTrue(decoded != null)
  assertTrue(decoded!!.header.blocksInfoAtEnd)
  assertTrue((decoded.header.flags and 0x200L) != 0L)
  val stream = streamOut.toByteArray()
  assertTrue(stream.copyOfRange(0, replacement.size).contentEquals(replacement))
  val shifted = decoded.blockInfo.nodes.single { it.path == nodeB.path }
  assertEquals(replacement.size.toLong(), shifted.offset)
  assertTrue(stream.copyOfRange(shifted.offset.toInt(), (shifted.offset + shifted.size).toInt()).contentEquals(nodeB.data))

  bundle.delete()
  output.delete()
 }

 @Test fun refusesUnsafeNodePathsBeforeRewriting() {
  val unsafePath = "../escape.txt"
  val node = FixtureNode(unsafePath, 4, ByteArray(128) { 5 })
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-unsafe-node-out", ".unity3d")
  output.writeText("keep existing destination")

  assertThrows(IllegalStateException::class.java) {
   UnityFsBundleRewriter.rewriteNode(bundle, output, unsafePath, ByteArray(128) { 6 })
  }

  assertEquals("keep existing destination", output.readText())
  assertTrue("The original bundle must remain byte-identical", bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun refusesOverlappingNodeRangesBeforeRewriting() {
  val nodeA = FixtureNode("CAB-overlap-a", 4, ByteArray(128) { 1 })
  val nodeB = FixtureNode("CAB-overlap-b", 0, ByteArray(128) { 2 })
  val bundle = buildBundle(listOf(nodeA, nodeB), nodeOffsets = listOf(0L, 64L))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-overlap-out", ".unity3d")
  output.writeText("keep existing destination")

  assertThrows(IllegalStateException::class.java) {
   UnityFsBundleRewriter.rewriteNode(bundle, output, nodeA.path, ByteArray(128) { 3 })
  }

  assertEquals("keep existing destination", output.readText())
  assertTrue("The original bundle must remain byte-identical", bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun rewriteLargeDirectoryPreservesAllNodesAndShiftedPayloads() {
  val untouchedCount = 4096
  val nodes = ArrayList<FixtureNode>(untouchedCount + 1)
  nodes += FixtureNode("CAB-target", 4, byteArrayOf(1))
  repeat(untouchedCount) { index ->
   val name = "node-" + index.toString().padStart(4, '0') + ".bin"
   nodes += FixtureNode(name, 0, byteArrayOf((index % 251).toByte()))
  }
  val bundle = buildBundle(nodes)
  val output = File.createTempFile("arabify-large-directory-out", ".unity3d")
  val replacement = byteArrayOf(7, 8)

  val report = UnityFsBundleRewriter.rewriteNode(bundle, output, "CAB-target", replacement)

  assertEquals(untouchedCount, report.shiftedNodeCount)
  val streamOut = ByteArrayOutputStream()
  val decoded = UnityFsBundleDecoder.decode(output, streamOut)
  assertTrue(decoded != null)
  assertEquals(untouchedCount + 1, decoded!!.blockInfo.nodes.size)
  val lastNode = decoded.blockInfo.nodes.single { it.path == nodes.last().path }
  assertEquals((untouchedCount + 1).toLong(), lastNode.offset)
  val stream = streamOut.toByteArray()
  assertTrue(
   stream.copyOfRange(lastNode.offset.toInt(), lastNode.offset.toInt() + lastNode.size.toInt())
    .contentEquals(nodes.last().data)
  )

  bundle.delete()
  output.delete()
 }

 @Test fun originalBundleIsNeverModified() {
  val nodeA = FixtureNode("CAB-aaaa", 4, ByteArray(2000) { 5 })
  val bundle = buildBundle(listOf(nodeA))
  val before = bundle.readBytes()
  val output = File.createTempFile("arabify-bundle-out", ".unity3d")
  UnityFsBundleRewriter.rewriteNode(bundle, output, nodeA.path, ByteArray(2500) { 6 })
  assertTrue(bundle.readBytes().contentEquals(before))
  bundle.delete()
  output.delete()
 }

 @Test fun refusesOutputPathThatAliasesInputThroughDotSegments() {
  val node = FixtureNode("CAB-alias", 4, ByteArray(128) { 7 })
  val bundle = buildBundle(listOf(node))
  val before = bundle.readBytes()
  val alias = File(bundle.parentFile, "missing-parent/../" + bundle.name)

  assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNode(bundle, alias, node.path, ByteArray(64) { 3 })
  }

  assertTrue("The original bundle must remain byte-identical", bundle.readBytes().contentEquals(before))
  bundle.delete()
 }

 @Test fun failedAtomicPublishPreservesExistingDestinationAndCleansTemporaryFile() {
  val node = FixtureNode("CAB-atomic", 4, ByteArray(256) { (it % 17).toByte() })
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val parent = createTempDir()
  val outputDirectory = File(parent, "existing-output")
  assertTrue(outputDirectory.mkdir())
  val sentinel = File(outputDirectory, "keep.txt")
  sentinel.writeText("do not replace")

  assertThrows(IOException::class.java) {
   UnityFsBundleRewriter.rewriteNode(bundle, outputDirectory, node.path, ByteArray(300) { 9 })
  }

  assertTrue(outputDirectory.isDirectory)
  assertEquals("do not replace", sentinel.readText())
  assertTrue(bundle.readBytes().contentEquals(original))
  assertTrue(
   "Temporary bundle files must be removed after a failed publish",
   parent.listFiles().orEmpty().none { it.name.startsWith(".arabify-unityfs-") }
  )
  bundle.delete()
  parent.deleteRecursively()
 }


 @Test fun rewriteNodesRejectsReplacementFileAliasingInputBundle() {
  val node = FixtureNode("CAB-input-alias", 4, ByteArray(128) { 1 })
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-input-alias-output", ".unity3d")
  output.writeText("keep existing destination")

  assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNodes(bundle, output, mapOf(node.path to bundle))
  }

  assertEquals("keep existing destination", output.readText())
  assertTrue("The original bundle must remain byte-identical", bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun rewriteNodesRejectsReplacementFileAliasingOutputDestination() {
  val node = FixtureNode("CAB-output-alias", 4, ByteArray(128) { 2 })
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-output-alias", ".unity3d")
  output.writeText("keep existing destination")

  assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNodes(bundle, output, mapOf(node.path to output))
  }

  assertEquals("keep existing destination", output.readText())
  assertTrue("The original bundle must remain byte-identical", bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun rewriteNodesRejectsSymlinkedReplacementFiles() {
  val node = FixtureNode("CAB-symlink", 4, ByteArray(128) { 3 })
  val bundle = buildBundle(listOf(node))
  val replacement = File.createTempFile("arabify-symlink-target", ".bin")
  replacement.writeBytes(ByteArray(128) { 4 })
  val link = File.createTempFile("arabify-symlink-source", ".bin")
  assertTrue(link.delete())
  Files.createSymbolicLink(link.toPath(), replacement.toPath())
  val output = File.createTempFile("arabify-symlink-output", ".unity3d")
  output.writeText("keep existing destination")

  assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNodes(bundle, output, mapOf(node.path to link))
  }

  assertEquals("keep existing destination", output.readText())
  bundle.delete()
  replacement.delete()
  Files.deleteIfExists(link.toPath())
  output.delete()
 }

 @Test fun refusesWhenDiskSpaceIsInsufficientAndPreservesDestination() {
  val node = FixtureNode("CAB-disk-budget", 4, ByteArray(100) { 1 })
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-disk-budget-output", ".unity3d")
  output.writeText("keep existing output")

  assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNode(
    bundle,
    output,
    node.path,
    ByteArray(600 * 1024) { 2 },
    availableDiskBytes = 1L
   )
  }

  assertEquals("keep existing output", output.readText())
  assertTrue("The source bundle must remain byte-identical", bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun refusesWhenCompressedInputUnderstatesTheFileBackedWorkingSet() {
  // The first storage block is raw and the second is highly compressible.
  // The old 4x-compressed-input estimate passed this budget even though the
  // original + rebuilt + compressed-data + output + verification files do not fit.
  val node = FixtureNode("CAB-disk-working-set", 4, ByteArray(64 * 1024) { 0 })
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-disk-working-set-output", ".unity3d")
  output.writeText("keep existing output")
  val replacement = ByteArray(64 * 1024) { 7 }
  val simulatedFreeBytes = maxOf(bundle.length() * 4L + 1L, node.data.size.toLong() * 3L)

  assertTrue("Fixture must expose the old compressed-size underestimation",
   simulatedFreeBytes > bundle.length() * 4L)
  assertTrue("The budget must still be below the actual decoded working set",
   simulatedFreeBytes < node.data.size.toLong() * 4L)

  val failure = assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNode(
    bundle, output, node.path, replacement, availableDiskBytes = simulatedFreeBytes
   )
  }

  assertTrue(failure.message?.contains("مساحة التخزين") == true)
  assertEquals("keep existing output", output.readText())
  assertTrue("The source bundle must remain byte-identical", bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun rewriteAboveTheOldHeapDerivedCapSucceedsFileBacked() {
  // The retired in-memory writer capped decoded streams at 16 MiB (heap/64);
  // the file-backed writer rebuilds an 18 MiB stream with constant heap.
  val big = kotlin.random.Random(42).nextBytes(18 * 1024 * 1024)
  val node = FixtureNode("CAB-big", 4, big)
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-big-rewrite-output", ".unity3d")
  val replacement = kotlin.random.Random(7).nextBytes(2 * 1024 * 1024)

  val report = UnityFsBundleRewriter.rewriteNode(bundle, output, node.path, replacement)

  assertEquals(replacement.size.toLong(), report.newNodeBytes)
  assertEquals(big.size.toLong(), report.oldNodeBytes)
  assertTrue(output.length() > 0L)
  assertTrue("The source bundle must remain byte-identical", bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun refusesExpandedStreamAboveTheConfiguredDecodedByteBudget() {
  val node = FixtureNode("CAB-budget", 4, ByteArray(100) { 1 })
  val bundle = buildBundle(listOf(node))
  val original = bundle.readBytes()
  val output = File.createTempFile("arabify-budget-output", ".unity3d")
  output.writeText("keep existing output")
  val limits = UnityFsDecodeLimits(maxTotalDecodedBytes = 200)

  assertThrows(IllegalArgumentException::class.java) {
   UnityFsBundleRewriter.rewriteNode(bundle, output, node.path, ByteArray(1_000) { 2 }, limits)
  }
  assertEquals("keep existing output", output.readText())
  assertTrue(bundle.readBytes().contentEquals(original))
  bundle.delete()
  output.delete()
 }

 @Test fun rewriteNodesRejectsReplacementFileChangedAfterRegistration() {
  val replacement = File.createTempFile("arabify-node-snapshot", ".bin")
  replacement.writeBytes("before".toByteArray())
  val registered = UnityFsBundleRewriter.NodeReplacement.ofFile("CAB-snapshot", replacement)
  replacement.writeBytes("change".toByteArray())

  val error = assertThrows(IllegalArgumentException::class.java) {
   registered.writeTo(ByteArrayOutputStream())
  }
  assertTrue(error.message!!.contains("تغير محتوى مصدر العقدة البديلة"))
  replacement.delete()
 }
}
