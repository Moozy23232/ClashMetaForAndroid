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

val resourceSource = file("src/foss/golang/clash/component/resource")
val refreshTools = file("overlays/refresh")
val refreshOutput = layout.buildDirectory.dir("generated/refresh").get().asFile
val refreshOverlay = refreshOutput.resolve("overlay.json")
val prepareRefreshOverlay = tasks.register<Exec>("prepareRefreshOverlay") {
    dependsOn(prepareHealthCheckOverlay)
    inputs.files(resourceSource.resolve("fetcher.go"), healthOverlay)
    inputs.dir(refreshTools)
    outputs.files(refreshOverlay, refreshOutput.resolve("fetcher.go"))
    workingDir(refreshTools)
    commandLine("go", "run", "prepare.go", resourceSource.absolutePath,
        healthOverlay.absolutePath, refreshOutput.absolutePath)
}

val groupSource = file("src/foss/golang/clash/adapter/outboundgroup")
val groupTools = file("overlays/outboundgroup")
val groupOutput = layout.buildDirectory.dir("generated/outboundgroup").get().asFile
val groupOverlay = groupOutput.resolve("overlay.json")
val prepareGroupOverlay = tasks.register<Exec>("prepareGroupOverlay") {
    dependsOn(prepareRefreshOverlay)
    inputs.files(groupSource.resolve("groupbase.go"), groupSource.resolve("selector.go"),
        groupSource.resolve("urltest.go"), groupSource.resolve("fallback.go"),
        providerSource.resolve("provider.go"), refreshOverlay)
    inputs.dir(groupTools)
    outputs.files(groupOverlay, groupOutput.resolve("groupbase.go"), groupOutput.resolve("selector.go"),
        groupOutput.resolve("urltest.go"), groupOutput.resolve("fallback.go"))
    workingDir(groupTools)
    commandLine("go", "run", "prepare.go", groupSource.absolutePath,
        refreshOverlay.absolutePath, groupOutput.absolutePath)
}

val logSource = file("src/foss/golang/clash/log")
val logBinding = golangSource.resolve("config/logcat.go")
val logTools = file("overlays/log")
val logOutput = layout.buildDirectory.dir("generated/log").get().asFile
val logOverlay = logOutput.resolve("overlay.json")
val prepareLogOverlay = tasks.register<Exec>("prepareLogOverlay") {
    dependsOn(prepareGroupOverlay)
    inputs.files(logSource.resolve("log.go"), logBinding, groupOverlay)
    inputs.dir(logTools)
    outputs.files(logOverlay, logOutput.resolve("log.go"), logOutput.resolve("logcat.go"))
    workingDir(logTools)
    commandLine("go", "run", "prepare.go", logSource.absolutePath, groupOverlay.absolutePath,
        logOutput.absolutePath, logBinding.absolutePath)
}

val delaySource = file("src/foss/golang/clash/adapter")
val delayTools = file("overlays/delay")
val delayOutput = layout.buildDirectory.dir("generated/delay").get().asFile
val delayOverlay = delayOutput.resolve("overlay.json")
val prepareDelayOverlay = tasks.register<Exec>("prepareDelayOverlay") {
    dependsOn(prepareLogOverlay)
    inputs.files(delaySource.resolve("adapter.go"), logOverlay)
    inputs.dir(delayTools)
    outputs.files(delayOverlay, delayOutput.resolve("adapter.go"))
    workingDir(delayTools)
    commandLine("go", "run", "prepare.go", delaySource.absolutePath, logOverlay.absolutePath,
        delayOutput.absolutePath)
}

val cacheSource = file("src/foss/golang/clash/common/lru")
val cacheTools = file("overlays/lru")
val cacheOutput = layout.buildDirectory.dir("generated/lru").get().asFile
val cacheOverlay = cacheOutput.resolve("overlay.json")
val prepareCacheOverlay = tasks.register<Exec>("prepareCacheOverlay") {
    dependsOn(prepareDelayOverlay)
    inputs.files(cacheSource.resolve("lrucache.go"), delayOverlay)
    inputs.dir(cacheTools)
    outputs.files(cacheOverlay, cacheOutput.resolve("lrucache.go"))
    workingDir(cacheTools)
    commandLine("go", "run", "prepare.go", cacheSource.absolutePath, delayOverlay.absolutePath,
        cacheOutput.absolutePath)
}

val pairSource = file("src/foss/golang/clash")
val pairTools = file("overlays/fakeip")
val pairOutput = layout.buildDirectory.dir("generated/fakeip").get().asFile
val pairOverlay = pairOutput.resolve("overlay.json")
val prepareFakeIpOverlay = tasks.register<Exec>("prepareFakeIpOverlay") {
    dependsOn(prepareCacheOverlay)
    inputs.files(pairSource.resolve("component/fakeip/pool.go"),
        pairSource.resolve("component/fakeip/cachefile.go"),
        pairSource.resolve("component/profile/cachefile/fakeip.go"),
        pairSource.resolve("dns/middleware.go"), pairSource.resolve("dns/enhancer.go"), cacheOverlay)
    inputs.dir(pairTools)
    outputs.files(pairOverlay, pairOutput.resolve("pool.go"), pairOutput.resolve("middleware.go"))
    workingDir(pairTools)
    commandLine("go", "run", "prepare.go", pairSource.absolutePath, cacheOverlay.absolutePath,
        pairOutput.absolutePath)
}

val receiveTools = file("overlays/udp_receive")
val receiveOutput = layout.buildDirectory.dir("generated/udp_receive").get().asFile
val receiveOverlay = receiveOutput.resolve("overlay.json")
val prepareReceiveOverlay = tasks.register<Exec>("prepareReceiveOverlay") {
    dependsOn(prepareFakeIpOverlay)
    inputs.files(pairSource.resolve("common/net/packet/packet_posix.go"), pairOverlay)
    inputs.dir(receiveTools)
    outputs.file(receiveOverlay)
    workingDir(receiveTools)
    commandLine("go", "run", "prepare.go", pairSource.absolutePath, pairOverlay.absolutePath,
        receiveOutput.absolutePath)
}

val packetClockTools = file("overlays/packet_clock")
val packetClockOutput = layout.buildDirectory.dir("generated/packet_clock").get().asFile
val packetClockFiles = listOf("packet.go", "packet_sing.go", "packet_enhance.go", "pipe.go")
val packetClockOverlay = packetClockOutput.resolve("overlay.json")
val preparePacketClockOverlay = tasks.register<Exec>("preparePacketClockOverlay") {
    dependsOn(prepareReceiveOverlay)
    inputs.files(packetClockFiles.map { pairSource.resolve("common/net/deadline/$it") })
    inputs.file(pairSource.resolve("component/sniffer/quic_sniffer.go"))
    inputs.file(pairSource.resolve("tunnel/tunnel.go"))
    inputs.file(pairSource.resolve("config/config.go"))
    inputs.file(pairSource.resolve("adapter/outbound/direct.go"))
    inputs.file(pairSource.resolve("constant/metadata.go"))
    inputs.file(pairSource.resolve("component/resolver/resolver.go"))
    inputs.file(receiveOverlay)
    inputs.dir(packetClockTools)
    outputs.file(packetClockOverlay)
    outputs.files(packetClockFiles.map { packetClockOutput.resolve(it) })
    outputs.file(packetClockOutput.resolve("quic_sniffer.go"))
    outputs.file(packetClockOutput.resolve("tunnel.go"))
    workingDir(packetClockTools)
    commandLine("go", "run", "prepare.go", pairSource.absolutePath, receiveOverlay.absolutePath,
        packetClockOutput.absolutePath)
}

val doqTools = file("overlays/doq_reconnect")
val doqOutput = layout.buildDirectory.dir("generated/doq_reconnect").get().asFile
val doqOverlay = doqOutput.resolve("overlay.json")
val prepareDoqOverlay = tasks.register<Exec>("prepareDoqOverlay") {
    dependsOn(preparePacketClockOverlay)
    inputs.file(cacheOutput.resolve("lrucache.go"))
    inputs.file(pairSource.resolve("common/arc/arc.go"))
    inputs.file(pairSource.resolve("common/arc/entry.go"))
    inputs.file(pairSource.resolve("common/singleflight/singleflight.go"))
    inputs.file(pairSource.resolve("dns/doq.go"))
    inputs.file(pairSource.resolve("dns/doh.go"))
    inputs.file(pairSource.resolve("dns/dot.go"))
    inputs.file(pairSource.resolve("dns/patch_android.go"))
    inputs.file(pairSource.resolve("dns/resolver.go"))
    inputs.file(pairSource.resolve("dns/util.go"))
    inputs.file(pairSource.resolve("dns/rcode.go"))
    inputs.file(pairSource.resolve("dns/client.go"))
    inputs.file(packetClockOverlay)
    inputs.dir(doqTools)
    outputs.file(doqOverlay)
    outputs.file(doqOutput.resolve("doq.go"))
    outputs.file(doqOutput.resolve("doh.go"))
    outputs.file(doqOutput.resolve("dot.go"))
    outputs.file(doqOutput.resolve("patch_android.go"))
    outputs.file(doqOutput.resolve("resolver.go"))
    outputs.file(doqOutput.resolve("util.go"))
    outputs.file(doqOutput.resolve("client.go"))
    workingDir(doqTools)
    commandLine("go", "run", "prepare.go", pairSource.absolutePath, packetClockOverlay.absolutePath,
        doqOutput.absolutePath)
}

val dialerTools = file("overlays/dialer")
val dialerOutput = layout.buildDirectory.dir("generated/dialer").get().asFile
val dialerSource = pairSource.resolve("component/dialer")
val dialerOverlay = dialerOutput.resolve("overlay.json")
val prepareDialerOverlay = tasks.register<Exec>("prepareDialerOverlay") {
    dependsOn(prepareDoqOverlay)
    inputs.file(dialerSource.resolve("dialer.go"))
    inputs.file(doqOverlay)
    inputs.dir(dialerTools)
    outputs.file(dialerOverlay)
    outputs.file(dialerOutput.resolve("dialer.go"))
    workingDir(dialerTools)
    commandLine("go", "run", "prepare.go", dialerSource.absolutePath, doqOverlay.absolutePath,
        dialerOutput.absolutePath)
}

val generalTools = file("overlays/general")
val generalOutput = layout.buildDirectory.dir("generated/general").get().asFile
val generalSource = pairSource.resolve("hub/executor")
val combinedOverlay = generalOutput.resolve("overlay.json")
val prepareGeneralOverlay = tasks.register<Exec>("prepareGeneralOverlay") {
    dependsOn(prepareDialerOverlay)
    inputs.file(dialerOverlay)
    inputs.file(generalSource.resolve("executor.go"))
    inputs.file(pairSource.resolve("adapter/provider/provider.go"))
    inputs.dir(generalTools)
    outputs.file(combinedOverlay)
    outputs.file(generalOutput.resolve("executor.go"))
    workingDir(generalTools)
    commandLine("go", "run", "prepare.go", generalSource.absolutePath, dialerOverlay.absolutePath,
        generalOutput.absolutePath)
}

tasks.withType(GolangBuildTask::class.java).configureEach {
    dependsOn(prepareGeneralOverlay)
    inputs.dir(generalTools)
    inputs.file(generalOutput.resolve("executor.go"))
    inputs.dir(dialerTools)
    inputs.file(dialerOutput.resolve("dialer.go"))
    inputs.dir(doqTools)
    inputs.file(doqOutput.resolve("doq.go"))
    inputs.file(doqOutput.resolve("doh.go"))
    inputs.file(doqOutput.resolve("dot.go"))
    inputs.file(doqOutput.resolve("patch_android.go"))
    inputs.file(doqOutput.resolve("resolver.go"))
    inputs.file(doqOutput.resolve("util.go"))
    inputs.file(doqOutput.resolve("client.go"))
    inputs.dir(packetClockTools)
    inputs.files(packetClockFiles.map { packetClockOutput.resolve(it) })
    inputs.file(packetClockOutput.resolve("quic_sniffer.go"))
    inputs.file(packetClockOutput.resolve("tunnel.go"))
    inputs.dir(receiveTools)
    inputs.dir(pairTools)
    inputs.files(pairOutput.resolve("pool.go"), pairOutput.resolve("middleware.go"))
    inputs.dir(cacheTools)
    inputs.file(cacheOutput.resolve("lrucache.go"))
    inputs.dir(delayTools)
    inputs.file(delayOutput.resolve("adapter.go"))
    inputs.dir(logTools)
    inputs.files(logOutput.resolve("log.go"), logOutput.resolve("logcat.go"))
    inputs.dir(golangSource)
    inputs.dir(timerTools)
    inputs.dir(rateTools)
    inputs.dir(healthTools)
    inputs.dir(refreshTools)
    inputs.file(refreshOutput.resolve("fetcher.go"))
    inputs.dir(groupTools)
    inputs.files(combinedOverlay, timerOutput.resolve("client.go"), rateOutput.resolve("manager.go"),
        healthOutput.resolve("healthcheck.go"), groupOutput.resolve("groupbase.go"), groupOutput.resolve("selector.go"),
        groupOutput.resolve("urltest.go"), groupOutput.resolve("fallback.go"))
    val option = "-overlay=${combinedOverlay.absolutePath}"
    doFirst {
        val build = this as GolangBuildTask
        val command = build.commandLine
        check(command.take(2) == listOf("go", "build"))
        build.commandLine(command.take(2) + option + command.drop(2))
        logger.lifecycle("$name uses the Android AnyTLS idle timer overlay and traffic clock plus lazy HealthCheck scheduling, overdue provider refresh and the selector cache including URLTest and Android log filtering plus Fallback selection and bounded delay history with isolated LRU snapshots and paired FakeIP writes plus synchronized UDP socket initialization, packet deadlines with concurrent read ownership and DoQ reconnect ownership plus DoH resolver cleanup and atomic Android system DNS snapshots and preference-only dual-stack fallback ticks plus scoped parse rollback and retired group checks")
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