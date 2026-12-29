import java.security.MessageDigest
import java.io.File
import java.net.URI

plugins {
    alias(libs.plugins.android.library)
}

data class ArchivePin(val archive: File, val url: String, val bytes: Long, val sha256: String) : java.io.Serializable

val sherpaOnnxVersion = libs.versions.sherpa.onnx.get()
val piperPhonemizeVersion = libs.versions.piper.phonemize.get()
val archives = listOf(
    ArchivePin(
        layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar").asFile,
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar",
        52_321_252L,
        "6420cfb86c2ef8462dadd77b2202b7430487bdfb2bc715e9ce2864871209a80e",
    ),
    ArchivePin(
        layout.projectDirectory.file("libs/piper-phonemize-$piperPhonemizeVersion.aar").asFile,
        "https://github.com/csukuangfj/piper-phonemize/releases/download/v$piperPhonemizeVersion/piper-phonemize-$piperPhonemizeVersion.aar",
        12_672_185L,
        "d0ed1cc8ac8029937a10099539ff4e532e4ec875a4745137283b618d9075daa2",
    ),
)
val prepareSherpaArchive = tasks.register("prepareSherpaArchive") {
    group = "build setup"
    description = "Explicitly downloads and verifies the pinned official Sherpa and Piper AARs."
    val pins = archives
    doLast {
        pins.forEach { (archive, url, bytes, sha256) ->
            SherpaArchivePreparation(URI(url), bytes, sha256).prepare(archive)
            logger.lifecycle("Verified ${archive.name} ($bytes bytes, SHA-256 $sha256)")
        }
    }
}
val verifySherpaArchive = tasks.register("verifySherpaArchive") {
    group = "verification"
    description = "Verifies the pinned Sherpa and Piper AARs offline without repairing them."
    mustRunAfter(prepareSherpaArchive)
    val pins = archives
    doLast {
        pins.forEach { (archive, url, bytes, sha256) ->
            SherpaArchivePreparation(URI(url), bytes, sha256).verify(archive)
        }
    }
}

val verifiedArchives = providers.of(VerifiedSherpaArchives::class) {
    parameters.archives.set(archives.map { it.archive })
    parameters.bytes.set(archives.map { it.bytes })
    parameters.sha256.set(archives.map { it.sha256 })
}

// AGP configures dependency declarations eagerly, even for archive preparation.
// Check only when a configuration is actually resolved.
configurations.configureEach {
    incoming.beforeResolve { verifiedArchives.get() }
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
    namespace = "io.github.ngoroth.offlinetranslator.sherpa"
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

    buildTypes.getByName("debug") {
        externalNativeBuild.cmake.arguments += "-DBUILD_WHISPER_COMPARISON=ON"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":speech-models"))
    // Public factory configuration types and isolated JNI tests use Sherpa SDK types.
    api(libs.sherpa.onnx.runtime) {
        artifact { type = "aar" }
    }
    implementation(libs.piper.phonemize.runtime) {
        artifact { type = "aar" }
    }

    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.json.jvm)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.named("preBuild").configure {
    dependsOn(verifySherpaArchive, packageTinyAsr)
}

tasks.register("assembleModelSmokeAndroidTest") {
    group = "verification"
    description = "Assembles the isolated real-weight smoke test package."
    dependsOn(":engine-sherpa-model-smoke:assembleModelSmokeAndroidTest")
}

tasks.register("connectedModelSmokeAndroidTest") {
    group = "verification"
    description = "Runs real-weight VAD and RU/EN ASR in a separate test application."
    dependsOn(":engine-sherpa-model-smoke:connectedModelSmokeAndroidTest")
}

// Keep the historical model-smoke fixtures in debug, not in the user-facing catalog.
abstract class ReleaseSpeechModelCatalog : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val catalog: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    @TaskAction fun generate() {
        val input = catalog.get().asFile
        val data = groovy.json.JsonSlurper().parse(input, "UTF-8") as Map<*, *>
        val models = (data["models"] as List<*>).map { it as Map<*, *> }.filter { model ->
            model["role"] != "ASR" || (model["adapter"] as Map<*, *>)["family"] == "tinyAsr"
        }
        val packageIds = models.flatMap { model ->
            (model["adapter"] as Map<*, *>).values.mapNotNull { (it as? Map<*, *>)?.get("packageId") }
        }.toSet()
        val packages = (data["packages"] as List<*>).filter { (it as Map<*, *>)["id"] in packageIds }
        check(packages.size == packageIds.size && models.isNotEmpty()) { "Incomplete release speech catalog" }
        val release = data.mapValues { (key, value) ->
            when (key) {
                "models" -> models
                "packages" -> packages
                else -> value
            }
        }
        assets.file(input.name).get().asFile.writeText(groovy.json.JsonOutput.toJson(release))
    }
}

val releaseSpeechModels = tasks.register<ReleaseSpeechModelCatalog>("releaseSpeechModels") {
    catalog.set(layout.projectDirectory.file("src/main/assets/speech-models.json"))
    assets.set(layout.buildDirectory.dir("generated/releaseSpeechModels"))
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(releaseSpeechModels, ReleaseSpeechModelCatalog::assets)
}

androidComponents.onVariants { variant ->
    variant.sources.assets?.addStaticSourceDirectory(tinyAssets.get().asFile.absolutePath)
}
