plugins {
 id("com.android.application")
 id("org.jetbrains.kotlin.android")
 id("org.jetbrains.kotlin.plugin.compose")
}
android {
 namespace = "com.omega.arabify"
 compileSdk = 36
 defaultConfig {
  applicationId = "com.omega.arabify"
  minSdk = 31
  targetSdk = 35
  ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
  testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  versionCode = 5
  versionName = "0.2.0"
 }
 buildTypes { release { isMinifyEnabled = false } }
 compileOptions {
  sourceCompatibility = JavaVersion.VERSION_17
  targetCompatibility = JavaVersion.VERSION_17
 }
 kotlinOptions { jvmTarget = "17" }
 buildFeatures { compose = true }
 sourceSets {
  // Share the real-format Unity fixture builders between the JVM suite and
  // the instrumented tests so the on-device Unity Mono pipeline test builds
  // the same UnityPy-validated fixtures. Not shipped in the app.
  getByName("test") { java.srcDir("src/sharedTestFixtures/java") }
  getByName("androidTest") { java.srcDir("src/sharedTestFixtures/java") }
 }
}
// Ren'Py is not part of the Android app. This task only exists so the translation-file tool can be
// run from a checkout without a second build: `gradle :app:renpyFill -PrenpyArgs="<project> <lang> <tsv>"`.
// A10's pipeline test reads the fixture app's APK, so the fixture is built before the JVM suite runs. It is a
// fixture, not a game: fixtures/binding-button.
tasks.matching { it.name == "testDebugUnitTest" || it.name == "testReleaseUnitTest" }.configureEach {
    dependsOn(":fixtures:binding-button:assembleDebug")
}

tasks.register<JavaExec>("renpyFill") {
 group = "renpy"
 description = "Fill a Ren'Py project's generated translation files from a TSV of originals and Arabic"
 dependsOn("compileDebugKotlin")
 classpath = files(
  layout.buildDirectory.dir("tmp/kotlin-classes/debug"),
 ) + configurations.getByName("debugRuntimeClasspath")
 mainClass.set("com.omega.arabify.RenpyCliKt")
 args = (project.findProperty("renpyArgs") as String? ?: "").split(" ").filter { it.isNotBlank() }
}
dependencies {
 implementation(platform("androidx.compose:compose-bom:2025.10.01"))
 implementation("androidx.core:core-ktx:1.17.0")
 implementation("androidx.activity:activity-compose:1.12.0")
 implementation("androidx.compose.ui:ui")
 implementation("androidx.compose.ui:ui-tooling-preview")
 implementation("androidx.compose.material3:material3")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
 implementation("com.google.mlkit:translate:17.0.3")
 implementation("io.github.reandroid:ARSCLib:1.4.0")
 implementation("org.lz4:lz4-java:1.8.0")
 implementation("org.tukaani:xz:1.10")
 implementation("com.android.tools.build:apksig:8.13.2")
 debugImplementation("androidx.compose.ui:ui-tooling")
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.json:json:20250517")
 androidTestImplementation("androidx.test:runner:1.6.2")
 androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
