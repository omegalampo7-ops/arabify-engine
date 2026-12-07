package com.omega.arabify
import org.junit.Assert.assertEquals
import org.junit.Test
class EngineDetectorTest {
 @Test fun unity()=assertEquals(GameEngine.UNITY,EngineDetector.detect(listOf("assets/bin/Data/Managed/Assembly-CSharp.dll")))
 @Test fun unreal()=assertEquals(GameEngine.UNREAL,EngineDetector.detect(listOf("assets/Paks/game.pak","assets/game.utoc")))
 @Test fun unrealNativeLibrary()=assertEquals(GameEngine.UNREAL,EngineDetector.detect(listOf("lib/arm64-v8a/libUE4.so")))
 @Test fun unityIl2Cpp()=assertEquals(GameEngine.UNITY,EngineDetector.detect(listOf("lib/arm64-v8a/libil2cpp.so")))
 @Test fun godot()=assertEquals(GameEngine.GODOT,EngineDetector.detect(listOf("assets/game.pck")))
 @Test fun androidDex()=assertEquals(GameEngine.ANDROID,EngineDetector.detect(listOf("classes.dex")))
 @Test fun unknown()=assertEquals(GameEngine.UNKNOWN,EngineDetector.detect(listOf("assets/image.png")))
 @Test fun godotNativeRuntime()=assertEquals(GameEngine.GODOT,EngineDetector.detect(listOf("lib/arm64-v8a/libgodot_android.so")))
 @Test fun godotProjectBinary()=assertEquals(GameEngine.GODOT,EngineDetector.detect(listOf("assets/project.binary")))
 @Test fun godotNameInFolderAloneIsNotGodot()=assertEquals(GameEngine.ANDROID,EngineDetector.detect(listOf("assets/godot_notes/readme.txt","classes.dex")))
 @Test fun godotEvidenceNamesThePath()=assertEquals("assets/main.pck",EngineDetector.godotEvidence(listOf("classes.dex","assets/main.pck")))
 @Test fun godotEvidenceNullWhenAbsent()=org.junit.Assert.assertNull(EngineDetector.godotEvidence(listOf("assets/app_version.json")))
 @Test fun setWithGodotInASplitIsGodotNotAndroid()=assertEquals(GameEngine.GODOT,EngineDetector.pickForSet(listOf(GameEngine.ANDROID,GameEngine.GODOT,GameEngine.UNKNOWN)))
 @Test fun setOfOnlyAndroidStaysAndroid()=assertEquals(GameEngine.ANDROID,EngineDetector.pickForSet(listOf(GameEngine.ANDROID,GameEngine.UNKNOWN)))
 @Test fun emptySetIsUnknown()=assertEquals(GameEngine.UNKNOWN,EngineDetector.pickForSet(emptyList()))
}
