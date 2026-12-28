import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "app.opensleep"
    compileSdk = 37
    ndkVersion = "29.0.13113456"

    defaultConfig {
        applicationId = "tech.opensleep"
        minSdk = 28
        targetSdk = 37
        versionCode = 20

        versionName = "1.0.7"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("Boolean", "DEBUG_PREMIUM", "false")

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "armeabi-v7a"))
        }

        externalNativeBuild {
            // LLM Hub's models and engines are 64-bit only.
            cmake { abiFilters("arm64-v8a") }
        }
    }

    // Opens LLM Hub's models for the engines (SharedModelFiles). llama.cpp itself comes built from LLM Hub, in jniLibs.
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        debug {
            // DEBUG_PREMIUM=true in local.properties unlocks premium in debug and preview builds, never in a release.
            val localProperties = Properties().apply {
                rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
            }
            buildConfigField("Boolean", "DEBUG_PREMIUM", "${localProperties.getProperty("DEBUG_PREMIUM").toBoolean()}")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("preview") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // llama.cpp picks its CPU variant and accelerator libraries from the app's library folder on disk.
            useLegacyPackaging = true
            // LLM Hub's build of LiteRT (src/main/jniLibs) in place of the one in litert-ynnpack.
            pickFirsts += "**/libLiteRt.so"
        }
    }

    bundle {
        language {
            enableSplit = false
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
    }
}

configurations.configureEach {
    exclude(group = "com.google.ai.edge.litert", module = "litert")
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.play.services.base)

    // Room
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // Health Connect
    implementation(libs.health.connect)

    // Coroutines
    implementation(libs.kotlinx.coroutines.android)

    // LiteRT-LM on-device LLM
    // LLM Hub's versions: litert-ynnpack takes the place of litert, and holds the same classes.
    implementation(libs.litertlm.android)
    implementation(libs.litert.npu.mediatek)
    implementation(libs.litert.npu.google.tensor)

    // Gemini Nano
    implementation(libs.mlkit.genai.common)
    implementation(libs.mlkit.genai.prompt)

    // TensorFlow Lite (YAMNet)
    implementation(libs.tensorflow.lite)

    // Serialization
    implementation(libs.kotlinx.serialization.json)

    // DataStore (settings)
    implementation(libs.datastore.preferences)

    // WorkManager (background downloads)
    implementation(libs.work.runtime.ktx)

    // Permissions UI
    implementation(libs.accompanist.permissions)

    // Google Play Billing
    implementation(libs.billing.ktx)

    // Tests
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions {
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}