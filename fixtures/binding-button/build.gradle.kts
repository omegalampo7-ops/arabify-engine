plugins {
    id("com.android.application")
}

android {
    namespace = "com.omega.fixture.binding"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.omega.fixture.binding"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
