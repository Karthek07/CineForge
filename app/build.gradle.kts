plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val media3 = "1.11.1"

// Login with approval: the Firebase values come from the GitHub secret FIREBASE_CONFIG (the text of google-services.json),
// never from the repository. Without it the app has no login (device tests, local builds).
val firebase: Map<String, String> = (System.getenv("AMARUDU_FIREBASE") ?: "").trim().let { t ->
    if (t.isEmpty()) return@let emptyMap()
    val j = groovy.json.JsonSlurper().parseText(t) as Map<*, *>
    val app = (j["client"] as List<*>).map { it as Map<*, *> }
        .first { ((it["client_info"] as Map<*, *>)["android_client_info"] as Map<*, *>?)?.get("package_name") == "com.cineforge.app" }
    val web = ((app["oauth_client"] as List<*>?).orEmpty() + ((((app["services"] as Map<*, *>?)?.get("appinvite_service") as Map<*, *>?)?.get("other_platform_oauth_client")) as List<*>?).orEmpty())
        .map { it as Map<*, *> }.first { (it["client_type"] as Number).toInt() == 3 }
    mapOf(
        "project" to (j["project_info"] as Map<*, *>)["project_id"].toString(),
        "key" to ((app["api_key"] as List<*>).first() as Map<*, *>)["current_key"].toString(),
        "web" to web["client_id"].toString(),
    )
}

android {
    namespace = "com.cineforge.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cineforge.app"
        minSdk = 29
        targetSdk = 36
        versionCode = (project.findProperty("vCode") as String?)?.toInt() ?: 127   // (vCode: the update test builds a "newer" app)
        versionName = "9.14.0"
        // The phone is arm64 (Snapdragon 8 Elite): ship only arm64 native code (keeps OpenCV small).
        ndk {
            abiFilters += listOf("arm64-v8a")
            // Instrumented tests on the x86_64 emulator (CI: -Pemu).
            if (project.hasProperty("emu")) abiFilters += listOf("x86_64")
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "UPDATE_REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: "Karthek07/CineForge"}\"")
        for (k in listOf("project", "key", "web")) buildConfigField("String", "ACCESS_${k.uppercase()}", "\"${firebase[k] ?: ""}\"")
    }

    signingConfigs {
        create("cine") {
            // Fixed personal key so every new build installs over the previous one.
            // The personal signing key lives in GitHub secrets (SIGNING_KEYSTORE_B64, SIGNING_PASSWORD), never in
            // the repository; CI writes it to signing/cineforge.keystore. Same key as always, so updates install over.
            val ks = rootProject.file("signing/cineforge.keystore")
            val pw = System.getenv("SIGNING_PASSWORD") ?: ""
            if (ks.exists() && pw.isNotEmpty()) {
                storeFile = ks
                storePassword = pw
                keyAlias = "cineforge"
                keyPassword = pw
            } else {
                // Without the secret (e.g. a local build) fall back to the standard debug key.
                val dbg = File(System.getProperty("user.home"), ".android/debug.keystore")
                storeFile = dbg; storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("cine")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("cine")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true; buildConfig = true }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
        // Compress native libraries in the APK (smaller download; OpenCV is large).
        jniLibs { useLegacyPackaging = true }
    }
}

dependencies {
    // The phone's own "Sign in with Google" sheet
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    testImplementation("junit:junit:4.13.2")

    // Google's video engine (playback, GPU effects, export)
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("junit:junit:4.13.2")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-effect:$media3")
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-common:$media3")

    // UI
    implementation(platform("androidx.compose:compose-bom:2026.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.annotation:annotation-experimental:1.4.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

    // Computer vision (feature tracking for stabilization), Maven Central, Apache-2.0
    implementation("org.opencv:opencv:4.14.0")
    // ONNX Runtime: video matting (RVM), segment anything (MobileSAM), LaMa fill.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")

    // On-device AI masks (free, no key, nothing uploaded): subjects / objects and people
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
    // Faces (best takes, smart reframe) and image labels (shot finder): bundled, on-device, free.
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.mlkit:image-labeling:17.0.9")
}
