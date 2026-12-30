@file:Suppress("UNUSED_VARIABLE")

import com.android.build.gradle.AppExtension
import com.android.build.gradle.BaseExtension
import java.net.URL
import java.util.*

buildscript {
    repositories {
        mavenCentral()
        google()
        maven("https://raw.githubusercontent.com/MetaCubeX/maven-backup/main/releases")
    }
    dependencies {
        classpath(libs.build.android)
        classpath(libs.build.kotlin.common)
        classpath(libs.build.kotlin.serialization)
        classpath(libs.build.ksp)
        classpath(libs.build.golang)
    }
}

// Fork fixed signing: decode the committed base64 keystore so every CI
// build is signed with the same key and can install over the previous one.
// (Upstream ships a password-less placeholder release.keystore; the fork
// key is intentionally public, see signing.properties.)
run {
    val encoded = rootProject.file("release.keystore.b64")
    if (encoded.exists()) {
        val decoded = Base64.getMimeDecoder()
            .decode(encoded.readText().trim())
        val keystore = rootProject.file("release.keystore")
        if (!keystore.exists() || !keystore.readBytes().contentEquals(decoded)) {
            keystore.writeBytes(decoded)
        }
    }
}

subprojects {
    repositories {
        mavenCentral()
        google()
        maven("https://raw.githubusercontent.com/MetaCubeX/maven-backup/main/releases")
    }

    val isApp = name == "app"

    apply(plugin = if (isApp) "com.android.application" else "com.android.library")

    fun queryConfigProperty(key: String): Any? {
        val localProperties = Properties()
        val localPropertiesFile = rootProject.file("local.properties")
        if (localPropertiesFile.exists()) {
            localProperties.load(localPropertiesFile.inputStream())
        } else {
            return null
        }
        return localProperties.getProperty(key)
    }

    extensions.configure<BaseExtension> {
        buildFeatures.buildConfig = true
        defaultConfig {
            if (isApp) {
                val customApplicationId = queryConfigProperty("custom.application.id") as? String?
                applicationId = customApplicationId.takeIf { it?.isNotBlank() == true } ?: "com.github.metacubex.clash"
            }

            project.name.let { name ->
                namespace = if (name == "app") "com.github.kr328.clash"
                else "com.github.kr328.clash.$name"
            }

            minSdk = 21
            targetSdk = 35

            versionName = "2.11.39"
            versionCode = 211039

            resValue("string", "release_name", "v$versionName")
            resValue("integer", "release_code", "$versionCode")

            if (isApp) {
                // Only Build Pre-Release sets this workflow-local sequence.
                // Other workflows and local builds are not ordered releases.
                val alphaSequence = System.getenv("ALPHA_RELEASE_SEQUENCE")?.toLongOrNull() ?: 0L
                val buildTime = System.getenv("ALPHA_BUILD_MS")?.toLongOrNull() ?: System.currentTimeMillis()
                buildConfigField("long", "ALPHA_RELEASE_SEQUENCE", "${alphaSequence}L")
                buildConfigField("long", "BUILD_TIME", "${buildTime}L")
                buildConfigField(
                    "String", "BUILD_SHA",
                    "\"${System.getenv("GITHUB_SHA") ?: "local"}\""
                )
            }

            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            }

            externalNativeBuild {
                cmake {
                    abiFilters("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                }
            }

            if (!isApp) {
                consumerProguardFiles("consumer-rules.pro")
            } else {
                setProperty("archivesBaseName", "cmfa-$versionName")
            }
        }

        ndkVersion = "29.0.14206865"

        compileSdkVersion(defaultConfig.targetSdk!!)

        if (isApp) {
            packagingOptions {
                resources {
                    excludes.add("DebugProbesKt.bin")
                }
            }
        }

        productFlavors {
            flavorDimensions("feature")

            val removeSuffix = (queryConfigProperty("remove.suffix") as? String)?.toBoolean() == true

            create("alpha") {
                isDefault = true
                dimension = flavorDimensionList[0]
                if (!removeSuffix) {
                    versionNameSuffix = ".Alpha"
                }


                buildConfigField("boolean", "PREMIUM", "Boolean.parseBoolean(\"false\")")

                resValue("string", "launch_name", "@string/launch_name_alpha")
                resValue("string", "application_name", "@string/application_name_alpha")

                if (isApp && !removeSuffix) {
                    applicationIdSuffix = ".alpha"
                }
            }

            create("meta") {

                dimension = flavorDimensionList[0]
                if (!removeSuffix) {
                    versionNameSuffix = ".Meta"
                }

                buildConfigField("boolean", "PREMIUM", "Boolean.parseBoolean(\"false\")")

                resValue("string", "launch_name", "@string/launch_name_meta")
                resValue("string", "application_name", "@string/application_name_meta")

                if (isApp && !removeSuffix) {
                    applicationIdSuffix = ".meta"
                }
            }
        }

        sourceSets {
            getByName("meta") {
                java.srcDirs("src/foss/java")
            }
            getByName("alpha") {
                java.srcDirs("src/foss/java")
            }
        }

        signingConfigs {
            val keystore = rootProject.file("signing.properties")
            // Fork fixed signing: Build Pre-Release overwrites
            // signing.properties from (empty) CI secrets, so blank or
            // missing values fall back to the fork key defaults that match
            // the keystore decoded from release.keystore.b64 above. This
            // keeps Build Debug and Build Pre-Release on the same fixed
            // signature, so APKs install over previous versions.
            if (keystore.exists() ||
                rootProject.file("release.keystore.b64").exists()
            ) {
                create("release") {
                    val prop = Properties().apply {
                        if (keystore.exists()) {
                            keystore.inputStream().use(this::load)
                        }
                    }

                    fun signingValue(key: String, fallback: String): String =
                        prop.getProperty(key)
                            ?.trim()
                            ?.trim('"')
                            ?.takeIf { it.isNotBlank() } ?: fallback

                    // Fork keystore decoded from release.keystore.b64 is
                    // PKCS12, not JKS; without this AGP rejects it.
                    storeType = "PKCS12"
                    storeFile = rootProject.file("release.keystore")
                    storePassword = signingValue("keystore.password", "cmfafork2026")
                    keyAlias = signingValue("key.alias", "cmfa")
                    keyPassword = signingValue("key.password", "cmfafork2026")
                }
            }
        }

        buildTypes {
            named("release") {
                isMinifyEnabled = isApp
                isShrinkResources = isApp
                signingConfig = signingConfigs.findByName("release") ?: signingConfigs["debug"]
                proguardFiles(
                    getDefaultProguardFile("proguard-android-optimize.txt"),
                    "proguard-rules.pro"
                )
            }
            named("debug") {
                versionNameSuffix = ".debug"
            }
        }

        buildFeatures.apply {
            dataBinding {
                isEnabled = name != "hideapi"
            }
        }

        if (isApp) {
            this as AppExtension

            splits {
                abi {
                    isEnable = true
                    isUniversalApk = true
                    reset()
                    include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                }
            }
        }

        compileOptions {
            sourceCompatibility = JavaVersion.VERSION_21
            targetCompatibility = JavaVersion.VERSION_21
        }
    }
}

task("clean", type = Delete::class) {
    delete(rootProject.buildDir)
}

tasks.wrapper {
    distributionType = Wrapper.DistributionType.ALL

    doLast {
        val sha256 = URL("$distributionUrl.sha256").openStream()
            .use { it.reader().readText().trim() }

        file("gradle/wrapper/gradle-wrapper.properties")
            .appendText("distributionSha256Sum=$sha256")
    }
}