import android.databinding.tool.ext.capitalizeUS
import com.github.kr328.golang.GolangBuildTask
import com.github.kr328.golang.GolangPlugin

plugins {
    kotlin("android")
    id("com.android.library")
    id("kotlinx-serialization")
    id("golang-android")
}

val golangSource = file("src/main/golang/native")

golang {
    sourceSets {
        create("alpha") {
            tags.set(listOf("foss","with_gvisor","cmfa"))
            srcDir.set(file("src/foss/golang"))
        }
        create("meta") {
            tags.set(listOf("foss","with_gvisor","cmfa"))
            srcDir.set(file("src/foss/golang"))
        }
        all {
            fileName.set("libclash.so")
            packageName.set("cfa/native")
        }
    }
}

android {
    productFlavors {
        all {
            externalNativeBuild {
                cmake {
                    arguments("-DGO_SOURCE:STRING=${golangSource}")
                    arguments("-DGO_OUTPUT:STRING=${GolangPlugin.outputDirOf(project, null, null)}")
                    arguments("-DFLAVOR_NAME:STRING=$name")
                }
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
}

dependencies {
    implementation(project(":common"))

    implementation(libs.androidx.core)
    implementation(libs.kotlin.coroutine)
    implementation(libs.kotlin.serialization.json)
    testImplementation("junit:junit:4.13.2")
}

// Only the generated Go build receives this overlay. Keep the pinned checkout intact.
val sessionSource = file("src/foss/golang/clash/transport/anytls/session")
val timerTools = file("overlays/anytls")
val timerOutput = layout.buildDirectory.dir("generated/anytls").get().asFile
val timerOverlay = timerOutput.resolve("overlay.json")
val prepareAnyTlsOverlay = tasks.register<Exec>("prepareAnyTlsOverlay") {
    inputs.file(sessionSource.resolve("client.go"))
    inputs.dir(timerTools)
    outputs.files(timerOverlay, timerOutput.resolve("client.go"))
    workingDir(timerTools)
    commandLine("go", "run", "prepare.go", sessionSource.absolutePath, timerOutput.absolutePath)
}

val statisticSource = file("src/foss/golang/clash/tunnel/statistic")
val rateTools = file("overlays/traffic")
val rateOutput = layout.buildDirectory.dir("generated/traffic").get().asFile
val rateOverlay = rateOutput.resolve("overlay.json")
val prepareTrafficOverlay = tasks.register<Exec>("prepareTrafficOverlay") {
    dependsOn(prepareAnyTlsOverlay)
    inputs.files(statisticSource.resolve("manager.go"), timerOverlay)
    inputs.dir(rateTools)
    outputs.files(rateOverlay, rateOutput.resolve("manager.go"))
    workingDir(rateTools)
    commandLine("go", "run", "prepare.go", statisticSource.absolutePath,
        timerOverlay.absolutePath, rateOutput.absolutePath)
}

val providerSource = file("src/foss/golang/clash/adapter/provider")
val healthTools = file("overlays/healthcheck")
val healthOutput = layout.buildDirectory.dir("generated/healthcheck").get().asFile
val healthOverlay = healthOutput.resolve("overlay.json")
val prepareHealthCheckOverlay = tasks.register<Exec>("prepareHealthCheckOverlay") {
    dependsOn(prepareTrafficOverlay)
    inputs.files(providerSource.resolve("healthcheck.go"), rateOverlay)
    inputs.dir(healthTools)
    outputs.files(healthOverlay, healthOutput.resolve("healthcheck.go"))
    workingDir(healthTools)
    commandLine("go", "run", "prepare.go", providerSource.absolutePath,
        rateOverlay.absolutePath, healthOutput.absolutePath)
}

val fakeIpSource = file("src/foss/golang/clash/component/fakeip")
val fakeIpTools = file("overlays/fakeip")
val fakeIpOutput = layout.buildDirectory.dir("generated/fakeip").get().asFile
val combinedOverlay = fakeIpOutput.resolve("overlay.json")
val prepareFakeIpOverlay = tasks.register<Exec>("prepareFakeIpOverlay") {
    dependsOn(prepareHealthCheckOverlay)
    inputs.files(fakeIpSource.resolve("cachefile.go"), healthOverlay)
    inputs.dir(fakeIpTools)
    outputs.files(combinedOverlay, fakeIpOutput.resolve("cachefile.go"))
    workingDir(fakeIpTools)
    commandLine("go", "run", "prepare.go", fakeIpSource.absolutePath,
        healthOverlay.absolutePath, fakeIpOutput.absolutePath)
}

tasks.withType(GolangBuildTask::class.java).configureEach {
    dependsOn(prepareFakeIpOverlay)
    inputs.dir(golangSource)
    inputs.dir(timerTools)
    inputs.dir(rateTools)
    inputs.dir(healthTools)
    inputs.dir(fakeIpTools)
    inputs.files(combinedOverlay, timerOutput.resolve("client.go"), rateOutput.resolve("manager.go"),
        healthOutput.resolve("healthcheck.go"), fakeIpOutput.resolve("cachefile.go"))
    val option = "-overlay=${combinedOverlay.absolutePath}"
    doFirst {
        val build = this as GolangBuildTask
        val command = build.commandLine
        check(command.take(2) == listOf("go", "build"))
        build.commandLine(command.take(2) + option + command.drop(2))
        logger.lifecycle("$name uses the Android AnyTLS idle timer, traffic clock, lazy HealthCheck clock, and FakeIP hot cache overlays")
    }
}

val abis = listOf("arm64-v8a" to "Arm64V8a", "armeabi-v7a" to "ArmeabiV7a", "x86" to "X86", "x86_64" to "X8664")

androidComponents.onVariants { variant ->
    val cmakeName = if (variant.buildType == "debug") "Debug" else "RelWithDebInfo"

    abis.forEach { (abi, goAbi) ->
        tasks.configureEach {
            if (name.startsWith("buildCMake$cmakeName[$abi]")) {
                dependsOn("externalGolangBuild${variant.name.capitalizeUS()}$goAbi")
                println("Set up dependency: $name -> externalGolangBuild${variant.name.capitalizeUS()}$goAbi")
            }
        }
    }
}