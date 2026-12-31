plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "app.irremote"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "app.irremote"
        minSdk = 19 // the LG G2 runs Android 4.4.2, so plain Views and no AndroidX
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The root helper loads the driver by path, so it has to be unpacked on install.
    packaging { jniLibs.useLegacyPackaging = true }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    testImplementation("junit:junit:4.13.2")
}

// The tests read the code library, so rerun them when it changes.
tasks.withType<Test>().configureEach {
    inputs.dir("src/main/assets")
    inputs.property("irLib", System.getenv("IR_LIB") ?: "")
}
