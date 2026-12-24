import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)

    android {
        namespace = "app.medley.shared"
        compileSdk { version = release(37) { minorApiLevel = 2 } }
        minSdk = libs.versions.minSdk.get().toInt()
        androidResources { enable = true }
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    // Desktop target: exists so the UI and the still renderer can be tested and
    // screenshotted on a build server without a phone. Not shipped.
    jvm { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

    // Kept compiling from day one so the shared code can never quietly become Android-only.
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            api(project(":engine"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.compose.resources)
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.lifecycle.runtime.compose)
            implementation(libs.coroutines.core)
        }
        androidMain.dependencies {
            implementation(libs.androidx.core)
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.exif)
            implementation(libs.serialization.json)
            implementation(libs.coroutines.android)
            implementation(libs.coroutines.playservices)
            implementation(libs.media3.transformer)
            implementation(libs.media3.effect)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.ui.compose)
            implementation(libs.mlkit.face)
            implementation(libs.mlkit.label)
            implementation(libs.mlkit.prompt)
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.compose.desktop.linux)
            implementation(libs.compose.desktop.macos)
            implementation(libs.coroutines.test)
        }
    }
}

compose.resources {
    packageOfResClass = "app.medley.resources"
}
