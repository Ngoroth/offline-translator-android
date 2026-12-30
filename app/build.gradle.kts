import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

val licenseAssets = layout.buildDirectory.dir("generated/licenseAssets")
val generateLicenseAssets = tasks.register<Sync>("generateLicenseAssets") {
    from(rootProject.layout.projectDirectory.file("docs/privacy-policy.md"))
    from(layout.projectDirectory.file("src/main/privacy/privacy-policy-ru.md"))
    from(rootProject.layout.projectDirectory.file("LICENSE"))
    from(rootProject.layout.projectDirectory.file("THIRD_PARTY_NOTICES.md"))
    from(rootProject.layout.projectDirectory.dir("LICENSES")) {
        exclude("piper-phonemize-*", "espeak-ng-*", "Tencent-Hy-MT2-*")
        into("LICENSES")
    }
    from(rootProject.layout.projectDirectory.file("engine-sherpa/THIRD_PARTY.md")) { into("engine-sherpa") }
    from(rootProject.layout.projectDirectory.file("engine-tinyasr/THIRD_PARTY.md")) { into("engine-tinyasr") }
    from(rootProject.layout.projectDirectory.file("engine-tencent/THIRD_PARTY.md")) { into("engine-tencent") }
    from(rootProject.layout.projectDirectory.file("engine-mozilla/THIRD_PARTY.md")) { into("engine-mozilla") }
    from(rootProject.layout.projectDirectory.dir("engine-mozilla/LICENSES")) { into("engine-mozilla/LICENSES") }
    into(licenseAssets.map { it.dir("licenses") })
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(generateLicenseAssets) }

val canonicalSmoke = rootProject.layout.projectDirectory.dir("test-data/corpus/v1/smoke")
val translationFixtureSources = rootProject.layout.projectDirectory.dir("test-data/corpus/translation")
val fixtureAliases = layout.buildDirectory.dir("generated/androidTestOfficialFixtureAliases/debug")
val generateDebugAndroidTestOfficialFixtureAliases = tasks.register<Sync>("generateDebugAndroidTestOfficialFixtureAliases") {
    val translationSourceDirectory = translationFixtureSources.asFile
    from(canonicalSmoke) {
        include("ru-2.wav", "en-2.wav", "ru-official-0.wav", "en-official-0.wav")
        rename("ru-official-0.wav", "speech-ru-fixture.wav")
        rename("en-official-0.wav", "speech-en-fixture.wav")
    }
    from(rootProject.layout.projectDirectory.dir("test-data/corpus/v1/quality/ru")) {
        include("common_voice_ru_18878647.wav", "common_voice_ru_18889191.wav")
        rename("common_voice_ru_18878647.wav", "short-human-ru-timer.wav")
        rename("common_voice_ru_18889191.wav", "short-human-ru-come.wav")
    }
    from(rootProject.layout.projectDirectory.dir("test-data/corpus/v1/quality/en")) {
        include("common_voice_en_1282109.wav", "common_voice_en_15903562.wav", "common_voice_en_18361303.wav")
        rename("common_voice_en_15903562.wav", "short-human-en-right.wav")
        rename("common_voice_en_18361303.wav", "short-human-en-aisle.wav")
        rename("common_voice_en_1282109.wav", "short-human-en-wait.wav")
    }
    from(rootProject.layout.projectDirectory.dir("test-data/conversation")) {
        include("nl-fleurs-test-0.wav", "nl-fleurs-test-1.wav", "manifest.json")
        into("conversation")
    }
    from(translationFixtureSources) {
        include("mozilla-v1/cases.jsonl", "mozilla-v1/warmup.jsonl", "v1/cases.jsonl", "v1/warmup.jsonl")
        into("translation")
    }
    into(fixtureAliases)
    doFirst {
        mapOf(
            "ru-2.wav" to (84750L to "b87fd606f933a92630f7661d57f244579fc627e213dc20f09e8c72d86b5f686d"),
            "en-2.wav" to (69006L to "2a1ea06dac28e6b1f695ddec090fcf111c4ed48628f8657b3c66b7dc43eaa9b7"),
            "ru-official-0.wav" to (101804L to "980b4327e684725859e437f05d15dfa4ec8afb994ef2e8fb356365af76547c41"),
            "en-official-0.wav" to (212044L to "6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f"),
            "common_voice_ru_18878647.wav" to (96812L to "c56d2b49c92ff19fb3779b9644b4e9da21aff5919ef4efed20b1054c78a5aac8"),
            "common_voice_en_15903562.wav" to (87596L to "1f1d013f7217228a03c293749a98de6197efdf16d81ee66ec82f2cf691bc1309"),
            "common_voice_ru_18889191.wav" to (84524L to "b0575a2591783d64d325d47f7127b3daf3d73810f703ac8e793a6dd5743269c4"),
            "common_voice_en_18361303.wav" to (100652L to "418cf7345bddc6aea09007564ac19d703c31c55c4a45a76ffe6ff0972a64c518"),
            "common_voice_en_1282109.wav" to (206636L to "5643c304164391cdb29c046c51433b82679d6001ef5689d22db7b6029a6acfc0"),
            "nl-fleurs-test-0.wav" to (207438L to "53cb19844ff097b3a603ba73e817173e9dbedf5e8522cec387e8c4f5dff56790"),
            "nl-fleurs-test-1.wav" to (140238L to "99ff8d08d87654dcefa2c52b8e2d5b3b6337624b606aa66874b747a9be88b0c1"),
        ).forEach { (name, pin) ->
            val file = inputs.files.files.single { it.name == name }
            require(file.length() == pin.first && MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } == pin.second) { "Official fixture mismatch: $name" }
        }
        mapOf(
            "mozilla-v1/cases.jsonl" to (11226L to "f5d0ffe50ae442d653e24fe7a74fcae70d2d4c6f854a737f045ec8f05dac3760"),
            "mozilla-v1/warmup.jsonl" to (3498L to "92411837c2a46a31ed5b1224316ea089e470b96cfb5ab90bc59ab909842ee124"),
            "v1/cases.jsonl" to (10291L to "bb060ef99b129f2ebb791656ad1286c0a0de8232ebdd334f729b21d1ace8a135"),
            "v1/warmup.jsonl" to (3693L to "5edb88309e80dc382729f093a73f5d9d7467e038ae5b6cba531e6fa25fae3c01"),
        ).forEach { (name, pin) ->
            val file = translationSourceDirectory.resolve(name)
            require(file.length() == pin.first && MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) } == pin.second) {
                "Translation source fixture mismatch: $name"
            }
        }
    }
}
tasks.matching { it.name == "preDebugAndroidTestBuild" || it.name == "mergeDebugAndroidTestAssets" }.configureEach {
    dependsOn(generateDebugAndroidTestOfficialFixtureAliases)
}

android {
    // Language changes must also work offline after a device-specific Play installation.
    bundle { language { enableSplit = false } }
    namespace = "io.github.ngoroth.offlinetranslator"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.ngoroth.offlinetranslator"
        minSdk = 34
        targetSdk = 36
        versionCode = 11
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
    }

    buildTypes.getByName("debug") {
        versionNameSuffix = "-debug"
        if (providers.gradleProperty("qaInstall").orNull?.toBooleanStrict() == true) {
            applicationIdSuffix = ".qa"
        }
    }

    buildTypes.getByName("release") {
        ndk.debugSymbolLevel = "SYMBOL_TABLE"
        optimization {
            enable = true
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    sourceSets.getByName("androidTest").assets.directories.apply {
        clear()
        add(fixtureAliases.get().asFile.absolutePath)
    }
    sourceSets.getByName("main").assets.directories.add(licenseAssets.get().asFile.absolutePath)
}

// SDK_INT=0 in host Android stubs selects DataStore's renameTo branch, which cannot
// replace existing files on Windows. Use the same release's real JVM file storage
// only for host tests; app and instrumented-test runtimes retain Android storage.
configurations.configureEach {
    if (name.endsWith("UnitTestRuntimeClasspath")) {
        resolutionStrategy.dependencySubstitution {
            substitute(module("androidx.datastore:datastore-core")).using(
                module("androidx.datastore:datastore-core-jvm:${libs.versions.datastore.get()}"),
            )
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":engine-tencent"))
    implementation(project(":engine-mozilla"))
    implementation(project(":engine-sherpa"))
    implementation(project(":engine-tinyasr"))
    implementation(project(":speech-models"))
    // `:engine-sherpa` owns the runtime through the root's local verified artifact repo.
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.datastore)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.json.jvm)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}
