package com.omega.arabify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real-game regression fixtures: two Unity 6 (6000.x) IL2CPP scene files
 * extracted unmodified from MIT-licensed APKs (see unity6realgame/NOTICE).
 *
 * Verified facts these tests pin down:
 *  - the full parse chain (header, metadata prefix, type table, object table)
 *    handles real Unity 6 SerializedFile v22 scenes;
 *  - Unity 6 scenes carry MonoBehaviour (class 114) objects but ZERO
 *    MonoScript (class 115) identity objects, so script identity can never
 *    come from scene MonoScript parsing on Unity 6 (any scripting backend);
 *  - exact object/MonoBehaviour counts, so a parser regression that silently
 *    drops or shifts objects fails loudly.
 */
class RealUnity6SceneFixtureTest {

    private data class Expectation(
        val fixture: String,
        val unityObjects: Int,
        val monoBehaviours: Int
    )

    private fun resourceBytes(name: String): ByteArray {
        val stream = javaClass.classLoader.getResourceAsStream("unity6realgame/$name")
        assertNotNull("missing fixture $name", stream)
        return stream!!.use { it.readBytes() }
    }

    private fun check(expectation: Expectation) {
        val bytes = resourceBytes(expectation.fixture)
        val header = UnitySerializedFileHeaderParser.parse(bytes.copyOf(64), bytes.size.toLong())
        assertNotNull("header rejected real Unity 6 scene ${expectation.fixture}", header)
        header!!
        assertEquals("real Unity 6 scenes are SerializedFile v22", 22, header.formatVersion)

        val metadata = bytes.copyOfRange(header.headerSize, header.headerSize + header.metadataSize.toInt())
        val prefix = UnitySerializedMetadataPrefixParser.parse(header, metadata)
        assertNotNull("metadata prefix rejected ${expectation.fixture}", prefix)
        val types = UnitySerializedTypeTableParser.parse(header, prefix!!, metadata)
        assertNotNull("type table rejected ${expectation.fixture}", types)
        val objects = UnitySerializedObjectTableParser.parse(header, types!!, metadata)
        assertNotNull("object table rejected ${expectation.fixture}", objects)
        objects!!

        assertEquals(expectation.unityObjects, objects.objects.size)
        fun countClass(classId: Int) = objects.objects.count { info ->
            info.typeId >= 0 && types.records.getOrNull(info.typeId)?.classId == classId
        }
        assertEquals(expectation.monoBehaviours, countClass(114))
        assertEquals(
            "Unity 6 scenes must not carry MonoScript identity objects " +
                "(identity comes from externals/metadata, not the scene)",
            0,
            countClass(115)
        )
        assertTrue(
            "object table must consume a sane share of the metadata",
            objects.bytesConsumed > metadata.size / 3
        )
    }

    @Test
    fun neonDropUnity6SceneParsesWithMonoBehavioursAndNoMonoScripts() {
        check(Expectation("unity6_neondrop_level1.serializedfile", unityObjects = 85, monoBehaviours = 25))
    }

    @Test
    fun flappyBappyUnity6SceneParsesWithMonoBehavioursAndNoMonoScripts() {
        check(Expectation("unity6_flappybappy_level1.serializedfile", unityObjects = 81, monoBehaviours = 20))
    }
}
