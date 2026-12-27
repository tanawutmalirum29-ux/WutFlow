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

val visionDigest = "bbbb4c51a55a53905af1daec995ca1aae355046f8839bb8c9f5ce9271394bc40"
val visionAssets = layout.buildDirectory.dir("generated/wutflow/vision-assets")
val packageVision by tasks.registering(Exec::class) {
    val output = visionAssets.get().file("vision/mobilenet-v3-small.tflite").asFile
    val script = rootProject.file("tools/vision_model.py")
    inputs.file(script)
    inputs.property("sha256", visionDigest)
    outputs.file(output)
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
        script, "--sha256", visionDigest, "--output", output)
}

android {
    sourceSets.getByName("main").assets.srcDir(visionAssets)
    namespace = "com.wutflow.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.wutflow.app"
        manifestPlaceholders["appLabel"] = "@string/app_name"
        manifestPlaceholders["accessLabel"] = "WutFlow • Hay Day"
        minSdk = 26
        targetSdk = 36
        versionCode = 9
        versionName = "0.4.0"
        buildConfigField("String", "EMBEDDER_SHA", "\"$visionDigest\"")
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
        debug {
            // Optional isolated test build for devices that already have the signed release.
            if (providers.gradleProperty("wutflowSideBySide").orNull == "true") {
                applicationIdSuffix = ".gridtest"
                manifestPlaceholders["appLabel"] = "WutFlow Grid Test"
                manifestPlaceholders["accessLabel"] = "WutFlow Grid Test • Hay Day"
            }
        }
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

tasks.configureEach { if (name == "preBuild") dependsOn(packageVision) }

tasks.configureEach {
    if (name == "preReleaseBuild" || name == "packageRelease" || name == "bundleRelease" || name == "assembleRelease") {
        dependsOn(verifyReleaseSigning)
    }
}
dependencies {
    implementation("com.google.ai.edge.litert:litert:1.4.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
