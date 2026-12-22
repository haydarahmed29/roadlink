import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.roadlink.audio"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    api(project(":core"))
    testImplementation(libs.junit)
}

// The codec tests run the real Opus library, compiled for the development machine.
val hostOpusDir = layout.buildDirectory.dir("host-opus")
val configureHostOpus by tasks.registering(Exec::class) {
    inputs.dir("src/main/cpp")
    outputs.file(hostOpusDir.map { it.file("CMakeCache.txt") })
    commandLine("cmake", "-S", file("src/main/cpp"), "-B", hostOpusDir.get().asFile, "-DCMAKE_BUILD_TYPE=Release")
}
val buildHostOpus by tasks.registering(Exec::class) {
    dependsOn(configureHostOpus)
    inputs.dir("src/main/cpp")
    outputs.file(hostOpusDir.map { it.file(System.mapLibraryName("roadlinkopus")) })
    commandLine("cmake", "--build", hostOpusDir.get().asFile, "--parallel", "4")
}
tasks.withType<Test>().configureEach {
    dependsOn(buildHostOpus)
    systemProperty("roadlink.opus.library", hostOpusDir.get().file(System.mapLibraryName("roadlinkopus")).asFile.path)
    // Only for DeviceVoiceTest, which needs a device with the app running.
    for (name in listOf("roadlink.room", "roadlink.host")) providers.gradleProperty(name).orNull?.let { systemProperty(name, it) }
    testLogging { events("passed", "failed", "skipped") }
}
