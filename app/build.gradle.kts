import java.security.MessageDigest

plugins {
    id("com.android.application")
}

// Version lives in BuildInfo.java so the Gradle and on-device (build.sh) builds always agree.
val buildInfo = file("src/main/java/app/buddy/assistant/BuildInfo.java").readText()
val appVersionName = Regex("""VERSION = "([^"]+)"""").find(buildInfo)!!.groupValues[1]
val appVersionCode = Regex("""VERSION_CODE = (\d+)""").find(buildInfo)!!.groupValues[1].toInt()

android {
    // proot for the built-in Linux ships as native libraries and must be extracted to disk to run
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
    namespace = "app.buddy.assistant"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.buddy.assistant"
        minSdk = 30
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersionName
    }

    // Release signing comes from environment variables (set as GitHub Actions secrets).
    // Without them, assembleRelease produces an unsigned APK.
    val keystorePath = System.getenv("BUDDY_KEYSTORE")
    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("BUDDY_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("BUDDY_KEY_ALIAS") ?: "buddy"
                keyPassword = System.getenv("BUDDY_KEY_PASSWORD") ?: System.getenv("BUDDY_KEYSTORE_PASSWORD")
            }
        }
    }

    // github: the release on GitHub, which updates itself from GitHub releases.
    // fdroid: built and signed by F-Droid from this source; the same app without the self-updater (F-Droid updates it).
    flavorDimensions += "store"
    productFlavors {
        create("github") { dimension = "store" }
        create("fdroid") { dimension = "store" }
    }

    // No Google-only dependency blob and no git details in the APK: F-Droid requires the first, and both keep the
    // fdroid APK the same whoever builds it (F-Droid's reproducible build compares its APK with the one on GitHub).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        debug {
            // Keep the internal candidate side-by-side with existing Buddy test and production installs.
            applicationIdSuffix = ".internal"
            versionNameSuffix = "-internal"
        }
        release {
            isMinifyEnabled = false
            vcsInfo.include = false
            if (keystorePath != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    // the formula engine (JLaTeXMath), kept as source under third_party/ (see third_party/README.md)
    sourceSets {
        getByName("main") {
            java.srcDir("../third_party/jlatexmath/java")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    buildFeatures {
        buildConfig = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// The complete runtime candidate is built only when the workflow stages these pinned payloads.
val buddyRuntimeEnabled = providers.gradleProperty("buddyRuntime").orNull == "true"
val buddyTunnelSha256 = providers.gradleProperty("buddyTunnelSha256").orNull
    ?: "f7c651958ffebf6e495d72f1406ee7603b6ebab3b77c211f9071e4b54904fb0e"
val buddyRuntimePayloads = mapOf(
    "src/main/jniLibs/arm64-v8a/libtunnel-client.so" to buddyTunnelSha256,
    "src/main/assets/runtime/rea-agents-6.5.0.tgz" to "531717a06e92ca651aab52691190f916fac044272c01f875e22c5e293218e699",
    "src/main/assets/runtime/rea-package-lock.json" to "0482085372c563c99b32519f51339eb280adc2bd83efdba6a8efd7cd4a49e9f0",
    "src/main/assets/runtime/termux-bridge-0.1.3.mjs" to "de8b033446e82b3e54570d681151cae5a8df2ef16e22f5d9bcc2757ecd0bb292",
    "src/main/assets/runtime/droidmcp-filesystem-0.4.0.mjs" to "75156254216e1b524d9e5eaac03fe113b432529a9bd1009e8698558c8d03a265",
    "src/main/assets/runtime/rea_tools_list_probe.mjs" to "f07c976c693e933a7c8b7e418fb609e1c4f7be231c0381bc81f31e5aa5368ec4"
)
val verifyBuddyRuntimePayloads = tasks.register("verifyBuddyRuntimePayloads") {
    doLast {
        buddyRuntimePayloads.forEach { (relativePath, expectedSha256) ->
            val payload = file(relativePath)
            require(payload.isFile) { "Missing pinned Buddy runtime payload: $relativePath" }
            val digest = MessageDigest.getInstance("SHA-256").digest(payload.readBytes())
            val actualSha256 = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
            require(actualSha256 == expectedSha256) {
                "Buddy runtime payload SHA-256 mismatch: $relativePath"
            }
        }
        println("BUDDY_RUNTIME_PAYLOADS_VERIFIED=6")
    }
}
if (buddyRuntimeEnabled) {
    tasks.named("preBuild").configure {
        dependsOn(verifyBuddyRuntimePayloads)
    }
}
