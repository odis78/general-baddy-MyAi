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
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The GitHub distribution must always use the project's permanent signing identity.
    // CI supplies the keystore only through GitHub Actions secrets; never commit it.
    // The F-Droid reproducibility rebuild is explicitly unsigned and may not request any GitHub variant.
    val requestedTaskNames = gradle.startParameter.taskNames
    val unsignedFdroidBuild = providers.gradleProperty("buddy.fdroid.unsigned").orNull == "true"
    if (unsignedFdroidBuild) {
        require(requestedTaskNames.isNotEmpty() && requestedTaskNames.all { it.contains("fdroid", ignoreCase = true) }) {
            "buddy.fdroid.unsigned=true is only allowed for F-Droid-only Gradle tasks"
        }
    }
    val keystorePath = System.getenv("BUDDY_KEYSTORE")
    signingConfigs {
        create("release") {
            if (!unsignedFdroidBuild) {
                storeFile = file(requireNotNull(keystorePath) { "BUDDY_KEYSTORE is required for signed GitHub releases" })
                storePassword = requireNotNull(System.getenv("BUDDY_KEYSTORE_PASSWORD")) { "BUDDY_KEYSTORE_PASSWORD is required" }
                keyAlias = requireNotNull(System.getenv("BUDDY_KEY_ALIAS")) { "BUDDY_KEY_ALIAS is required" }
                keyPassword = requireNotNull(System.getenv("BUDDY_KEY_PASSWORD")) { "BUDDY_KEY_PASSWORD is required" }
            }
        }
    }

    // github: the release on GitHub, which updates itself from GitHub releases.
    // fdroid: built from this source and signed by F-Droid; the same app without the self-updater (F-Droid updates it).
    // This isolated recovery branch uses a distinct GitHub-flavor package so it can coexist with installed Buddy.
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            applicationIdSuffix = ".internal"
        }
        create("fdroid") { dimension = "store" }
    }

    // No Google-only dependency blob and no git details in the APK: F-Droid requires the first, and both keep the
    // fdroid APK the same whoever builds it (F-Droid's reproducible build compares its APK with the one on GitHub).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            vcsInfo.include = false
            signingConfig = if (unsignedFdroidBuild) null else signingConfigs.getByName("release")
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

    buildFeatures {
        buildConfig = false
    }
}


dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
