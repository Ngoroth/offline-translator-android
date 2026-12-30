import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.library)
}

val tinyRoot = layout.projectDirectory.dir(".native-cache/tinyasr")
val tinyLock = layout.projectDirectory.file("tinyasr.lock")
val tinyAssets = layout.buildDirectory.dir("generated/tinyAssets")
val verifyTinyAsr = tasks.register("verifyTinyAsr") {
    group = "verification"
    val root = tinyRoot.asFile
    val lock = tinyLock.asFile
    inputs.files(lock, root)
    doLast {
        val expected = lock.readLines().map { row ->
            val (digest, bytes, path) = row.split(' ')
            val file = root.resolve(path)
            check(file.isFile && file.length() == bytes.toLong()) {
                "Missing or truncated $path. Run python tools/android/prepare-tinyasr.py"
            }
            val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            check(actual.joinToString("") { "%02x".format(it) } == digest) { "Unexpected TinyASR file: $path" }
            path
        }.toSet()
        check(root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.toSet() == expected) {
            "Unexpected file in TinyASR cache"
        }
    }
}
val packageTinyAsr = tasks.register<Sync>("packageTinyAsr") {
    dependsOn(verifyTinyAsr)
    from(tinyRoot.dir("models")) { into("tinyasr"); rename("(.+)\\.gz", "$1.data") }
    into(tinyAssets)
}

android {
    namespace = "io.github.ngoroth.offlinetranslator.tinyasr"
    compileSdk = 37
    ndkVersion = "28.2.13676358"
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    defaultConfig {
        minSdk = 23
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
        externalNativeBuild {
            cmake { arguments += "-DANDROID_STL=c++_static" }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":speech-models"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.named("preBuild").configure { dependsOn(packageTinyAsr) }

androidComponents.onVariants { variant ->
    variant.sources.assets?.addStaticSourceDirectory(tinyAssets.get().asFile.absolutePath)
}
