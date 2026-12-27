plugins {
    id("com.android.application")
}

val signingEnvironment = listOf(
    "WUTFLOW_KEYSTORE_PATH", "WUTFLOW_KEYSTORE_PASSWORD",
    "WUTFLOW_KEY_ALIAS", "WUTFLOW_KEY_PASSWORD"
).associateWith { providers.environmentVariable(it).orNull }
val releaseSigningReady = signingEnvironment.values.all { !it.isNullOrBlank() }
val verifyReleaseSigning by tasks.registering {
    group = "verification"
    description = "Require all WutFlow release signing inputs."
    doLast {
        check(releaseSigningReady) {
            "Release signing requires WUTFLOW_KEYSTORE_PATH, WUTFLOW_KEYSTORE_PASSWORD, WUTFLOW_KEY_ALIAS and WUTFLOW_KEY_PASSWORD."
        }
        check(file(signingEnvironment.getValue("WUTFLOW_KEYSTORE_PATH")!!).isFile) {
            "WutFlow release keystore is missing."
        }
    }
}

android {
    namespace = "com.wutflow.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.wutflow.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "0.1.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = file(signingEnvironment.getValue("WUTFLOW_KEYSTORE_PATH")!!)
                storeType = "PKCS12"
                storePassword = signingEnvironment.getValue("WUTFLOW_KEYSTORE_PASSWORD")
                keyAlias = signingEnvironment.getValue("WUTFLOW_KEY_ALIAS")
                keyPassword = signingEnvironment.getValue("WUTFLOW_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    lint { abortOnError = true }
}

tasks.configureEach {
    if (name == "preReleaseBuild" || name == "packageRelease" || name == "bundleRelease" || name == "assembleRelease") {
        dependsOn(verifyReleaseSigning)
    }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
