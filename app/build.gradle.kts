import java.security.spec.X509EncodedKeySpec
import java.security.Signature
import java.security.KeyFactory
import java.security.MessageDigest
import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
}

// Retired installer switches must never silently produce an APK for a different package.
require(listOf("wutflowSideBySide", "wutflowVisionTrial").none { providers.gradleProperty(it).isPresent }) {
    "WutFlow ships only the signed com.wutflow.app release. Remove obsolete trial build flags."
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

val visionRoot = rootProject.file("wutflow-vision")
// Each official APK bundles the current signed compatible channel automatically.
// Explicit legacy overrides are for local debug experiments only.
val visionChannel = JsonSlurper().parse(visionRoot.resolve("latest-v5.json")) as Map<*,*>
check(visionChannel["schema"] == 5) { "Unexpected AI update channel" }
val latestVisionVersion = visionChannel["version"] as String
val visionVersion = providers.gradleProperty("visionVersion").orElse(latestVisionVersion).get()
require(visionVersion.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")))
verifyReleaseSigning.configure {
    doFirst { check(visionVersion == latestVisionVersion) { "Official APK must include the latest signed AI snapshot" } }
}
val visionAssets = tasks.register<Sync>("prepareVisionAssets") {
    val folder = visionRoot.resolve("releases/$visionVersion")
    val baseFiles = listOf("manifest.json", "manifest.sig", "model.tflite", "labels.json", "objects.json",
        "preprocessing.json", "thresholds.json", "embeddings.bin", "LICENSE")
    val manifest = JsonSlurper().parse(folder.resolve("manifest.json")) as Map<*,*>
    val inventory = manifest["files"] as Map<*,*>
    val files = baseFiles + listOf("reviewed.wfai","proposals.json","layout.json").filter { inventory.containsKey(it) }
    val components = visionVersion.split('.').map { it.toInt() }
    val modern = components[0] > 1 || components[0] == 1 && components[1] >= 2
    val epoch3 = components[0] > 1 || components[0] == 1 && (components[1] > 6 || components[1] == 6 && components[2] >= 3)
    check(inventory.keys.toSet() == files.drop(2).toSet()) { "Unexpected signed AI files" }
    inputs.property("aiVersion",visionVersion)
    from(folder) { include(files); into("vision") }
    from(visionRoot.resolve("release-public.der"))
    from(visionRoot.resolve("release-public-v2.der"))
    from(visionRoot.resolve("release-public-v3.der"))
    into(layout.buildDirectory.dir("visionAssets"))
    doFirst {
        files.forEach { check(folder.resolve(it).isFile) { "Missing AI file $it" } }
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initVerify(KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(visionRoot.resolve(if(epoch3) "release-public-v3.der" else if(modern) "release-public-v2.der" else "release-public.der").readBytes())))
        signature.update(folder.resolve("manifest.json").readBytes())
        check(signature.verify(folder.resolve("manifest.sig").readBytes()))
        check(manifest["ai_version"] == visionVersion)
        for (name in files.drop(2)) {
            val entry = inventory[name] as Map<*,*>
            val data = folder.resolve(name).readBytes()
            val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            check(entry["bytes"] == data.size && entry["sha256"] == hash) { "AI integrity failure: $name" }
        }
    }
}

// Test the exact signed release through the installed Android verifier, without network.
val aiReleaseTestAssets = tasks.register<Sync>("prepareAiReleaseTestAssets") {
    from(visionRoot.resolve("releases/1.2.0")) { into("ai-1.2.0") }
    from(visionRoot.resolve("latest-v5.json")) { into("ai-1.2.0") }
    into(layout.buildDirectory.dir("aiReleaseTestAssets"))
}

// A planner catalogue built for other dynamics must never become an
// active hint bank. Normalise line endings for identical JVM/Android IDs.
val wpDynamicsId = MessageDigest.getInstance("SHA-256").run {
    for (name in listOf("PoolPhysics", "PoolMouths", "SoloPractice", "PoolBoard",
            "PoolShotPlanner", "PoolCombinations", "PoolNomination", "PoolUncertainty")) {
        val src = file("src/main/java/com/wutflow/app/pool/$name.kt")
        update(src.readText().replace("\r\n", "\n").toByteArray())
    }
    digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

android {
    // Legacy map fixtures exercise upgrades only. Never ship them in the app.
    sourceSets["test"].kotlin.srcDir("src/sharedTest/java")
    sourceSets["androidTest"].kotlin.srcDir("src/sharedTest/java")
    sourceSets["androidTest"].assets.srcDir(layout.buildDirectory.dir("aiReleaseTestAssets").get().asFile)
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("visionAssets").get().asFile)

    namespace = "com.wutflow.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.wutflow.app"
        buildConfigField("String", "WP_DYNAMICS_ID", "\"$wpDynamicsId\"")
        manifestPlaceholders["appLabel"] = "@string/app_name"
        manifestPlaceholders["accessLabel"] = "WutFlow • Hay Day"
        minSdk = 26
        targetSdk = 36
        versionCode = 170
        versionName = "1.4.6"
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
    if (name == "preBuild") dependsOn(visionAssets)
    if (name == "mergeDebugAndroidTestAssets") dependsOn(aiReleaseTestAssets)
    if (name == "preReleaseBuild" || name == "packageRelease" || name == "bundleRelease" || name == "assembleRelease") {
        dependsOn(verifyReleaseSigning)
    }
}
dependencies {
    implementation("com.google.ai.edge.litert:litert:1.4.1")
    implementation("androidx.core:core:1.20.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
