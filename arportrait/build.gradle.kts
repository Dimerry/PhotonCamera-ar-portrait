plugins {
    alias(libs.plugins.android.library)
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dimerry.artrack"
    compileSdk = 36

    defaultConfig {
        minSdk = 30
        buildConfigField(
            "String",
            "UPDATE_FEED_URL",
            "\"https://api.github.com/repos/Dimerry/ar-portrait-Android/releases/latest\""
        )
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    lint {
        checkReleaseBuilds = false
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

}

dependencies {
    implementation("androidx.activity:activity:1.8.2")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("androidx.media3:media3-common:1.10.0")
    implementation("androidx.media3:media3-effect:1.10.0")
    implementation("androidx.media3:media3-transformer:1.10.0")
}

// ---------------------------------------------------------------------------
// TraceAR Rust 内核：把 native/ 编译成 arportrait/src/main/jniLibs/<abi>/libtracear.so。
// 源码/脚本没变且 .so 已存在时 Gradle 会跳过（不需要本机装 Rust）。
// ---------------------------------------------------------------------------
val tracearAbis = listOf("arm64-v8a")
val tracearSo = { abi: String -> file("src/main/jniLibs/$abi/libtracear.so") }
val tracearSources = fileTree(rootProject.file("native")) {
    include("**/*.rs", "**/Cargo.toml", "**/Cargo.lock")
}
tracearSources.from(rootProject.file("tools/build-tracear.sh"))
val buildTracearNative = tasks.register<Exec>("buildTracearNative") {
    group = "build"
    description = "Build the vendored TraceAR Rust core as Android .so files"
    workingDir(rootProject.projectDir)
    commandLine("bash", "tools/build-tracear.sh")
    environment("TRACEAR_ABIS", tracearAbis.joinToString(" "))
    inputs.files(tracearSources)
    outputs.files(tracearAbis.map(tracearSo))
}
tasks.named("preBuild").configure { dependsOn(buildTracearNative) }
