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
    inputs.files(sessionSource.resolve("client.go"), sessionSource.resolve("session.go"))
    inputs.dir(timerTools)
    outputs.files(timerOverlay, timerOutput.resolve("client.go"), timerOutput.resolve("session.go"))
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
val fakeIpOverlay = fakeIpOutput.resolve("overlay.json")
val prepareFakeIpOverlay = tasks.register<Exec>("prepareFakeIpOverlay") {
    dependsOn(prepareHealthCheckOverlay)
    inputs.files(fakeIpSource.resolve("cachefile.go"), healthOverlay)
    inputs.dir(fakeIpTools)
    outputs.files(fakeIpOverlay, fakeIpOutput.resolve("cachefile.go"))
    workingDir(fakeIpTools)
    commandLine("go", "run", "prepare.go", fakeIpSource.absolutePath,
        healthOverlay.absolutePath, fakeIpOutput.absolutePath)
}

val resourceSource = file("src/foss/golang/clash/component/resource")
val resourceTools = file("overlays/resource")
val resourceOutput = layout.buildDirectory.dir("generated/resource").get().asFile
val resourceOverlay = resourceOutput.resolve("overlay.json")
val prepareResourceOverlay = tasks.register<Exec>("prepareResourceOverlay") {
    dependsOn(prepareFakeIpOverlay)
    inputs.files(resourceSource.resolve("fetcher.go"), fakeIpOverlay)
    inputs.dir(resourceTools)
    outputs.files(resourceOverlay, resourceOutput.resolve("fetcher.go"))
    workingDir(resourceTools)
    commandLine("go", "run", "prepare.go", resourceSource.absolutePath,
        fakeIpOverlay.absolutePath, resourceOutput.absolutePath)
}

val logSource = file("src/foss/golang/clash/log")
val logTools = file("overlays/log")
val logOutput = layout.buildDirectory.dir("generated/log").get().asFile
val logOverlay = logOutput.resolve("overlay.json")
val prepareLogOverlay = tasks.register<Exec>("prepareLogOverlay") {
    dependsOn(prepareResourceOverlay)
    inputs.files(logSource.resolve("log.go"), resourceOverlay)
    inputs.dir(logTools)
    outputs.files(logOverlay, logOutput.resolve("log.go"))
    workingDir(logTools)
    commandLine("go", "run", "prepare.go", logSource.absolutePath,
        resourceOverlay.absolutePath, logOutput.absolutePath)
}

val dnsSource = file("src/foss/golang/clash/dns")
val dnsTools = file("overlays/dns")
val dnsOutput = layout.buildDirectory.dir("generated/dns").get().asFile
val dnsOverlay = dnsOutput.resolve("overlay.json")
val prepareDnsOverlay = tasks.register<Exec>("prepareDnsOverlay") {
    dependsOn(prepareLogOverlay)
    inputs.files(dnsSource.resolve("resolver.go"), dnsSource.resolve("util.go"), dnsSource.resolve("middleware.go"), logOverlay)
    inputs.dir(dnsTools)
    outputs.files(dnsOverlay, dnsOutput.resolve("resolver.go"), dnsOutput.resolve("util.go"), dnsOutput.resolve("middleware.go"))
    workingDir(dnsTools)
    commandLine("go", "run", "prepare.go", dnsSource.absolutePath,
        logOverlay.absolutePath, dnsOutput.absolutePath)
}

val lruSource = file("src/foss/golang/clash/common/lru")
val lruTools = file("overlays/lru")
val lruOutput = layout.buildDirectory.dir("generated/lru").get().asFile
val lruOverlay = lruOutput.resolve("overlay.json")
val prepareLruOverlay = tasks.register<Exec>("prepareLruOverlay") {
    dependsOn(prepareDnsOverlay)
    inputs.files(lruSource.resolve("lrucache.go"), dnsOverlay)
    inputs.dir(lruTools)
    outputs.files(lruOverlay, lruOutput.resolve("lrucache.go"))
    workingDir(lruTools)
    commandLine("go", "run", "prepare.go", lruSource.absolutePath,
        dnsOverlay.absolutePath, lruOutput.absolutePath)
}

val udpSource = file("src/foss/golang/clash/tunnel")
val udpTools = file("overlays/udp")
val udpOutput = layout.buildDirectory.dir("generated/udp").get().asFile
val udpOverlay = udpOutput.resolve("overlay.json")
val prepareUdpOverlay = tasks.register<Exec>("prepareUdpOverlay") {
    dependsOn(prepareLruOverlay)
    inputs.files(udpSource.resolve("connection.go"), lruOverlay)
    inputs.dir(udpTools)
    outputs.files(udpOverlay, udpOutput.resolve("connection.go"))
    workingDir(udpTools)
    commandLine("go", "run", "prepare.go", udpSource.absolutePath,
        lruOverlay.absolutePath, udpOutput.absolutePath)
}

val trackerTools = file("overlays/tracker")
val trackerOutput = layout.buildDirectory.dir("generated/tracker").get().asFile
val trackerOverlay = trackerOutput.resolve("overlay.json")
val prepareTrackerOverlay = tasks.register<Exec>("prepareTrackerOverlay") {
    dependsOn(prepareUdpOverlay)
    inputs.files(statisticSource.resolve("tracker.go"), udpOverlay)
    inputs.dir(trackerTools)
    outputs.files(trackerOverlay, trackerOutput.resolve("tracker.go"))
    workingDir(trackerTools)
    commandLine("go", "run", "prepare.go", statisticSource.absolutePath,
        udpOverlay.absolutePath, trackerOutput.absolutePath)
}

val rulesCommonSource = file("src/foss/golang/clash/rules/common")
val rulesTools = file("overlays/rules")
val rulesOutput = layout.buildDirectory.dir("generated/rules").get().asFile
val rulesOverlay = rulesOutput.resolve("overlay.json")
val prepareRulesOverlay = tasks.register<Exec>("prepareRulesOverlay") {
    dependsOn(prepareTrackerOverlay)
    inputs.files(
        rulesCommonSource.resolve("domain_suffix.go"),
        rulesCommonSource.resolve("domain_keyword.go"),
        rulesCommonSource.resolve("domain.go"),
        rulesCommonSource.resolve("process.go"),
        rulesCommonSource.resolve("ipcidr.go"),
        rulesCommonSource.resolve("ipsuffix.go"),
        rulesCommonSource.resolve("uid.go"),
        rulesCommonSource.resolve("geosite.go"),
        rulesCommonSource.resolve("geoip.go"),
        rulesCommonSource.resolve("ipasn.go"),
        rulesCommonSource.resolve("domain_wildcard.go"),
        trackerOverlay,
    )
    inputs.dir(rulesTools)
    outputs.files(
        rulesOverlay,
        rulesOutput.resolve("domain_suffix.go"),
        rulesOutput.resolve("domain_keyword.go"),
        rulesOutput.resolve("domain.go"),
        rulesOutput.resolve("process.go"),
        rulesOutput.resolve("ipcidr.go"),
        rulesOutput.resolve("ipsuffix.go"),
        rulesOutput.resolve("uid.go"),
        rulesOutput.resolve("geosite.go"),
        rulesOutput.resolve("geoip.go"),
        rulesOutput.resolve("ipasn.go"),
        rulesOutput.resolve("domain_wildcard.go"),
    )
    workingDir(rulesTools)
    commandLine("go", "run", "prepare.go", rulesCommonSource.absolutePath,
        trackerOverlay.absolutePath, rulesOutput.absolutePath)
}

val trieSource = file("src/foss/golang/clash/component/trie")
val trieTools = file("overlays/trie")
val trieOutput = layout.buildDirectory.dir("generated/trie").get().asFile
val trieOverlay = trieOutput.resolve("overlay.json")
val prepareTrieOverlay = tasks.register<Exec>("prepareTrieOverlay") {
    dependsOn(prepareRulesOverlay)
    inputs.files(trieSource.resolve("domain.go"), trieSource.resolve("domain_set.go"), rulesOverlay)
    inputs.dir(trieTools)
    outputs.files(trieOverlay, trieOutput.resolve("domain.go"), trieOutput.resolve("domain_set.go"))
    workingDir(trieTools)
    commandLine("go", "run", "prepare.go", trieSource.absolutePath,
        rulesOverlay.absolutePath, trieOutput.absolutePath)
}

val snifferSource = file("src/foss/golang/clash/component/sniffer")
val snifferTools = file("overlays/sniffer")
val snifferOutput = layout.buildDirectory.dir("generated/sniffer").get().asFile
val snifferOverlay = snifferOutput.resolve("overlay.json")
val prepareSnifferOverlay = tasks.register<Exec>("prepareSnifferOverlay") {
    dependsOn(prepareTrieOverlay)
    inputs.files(snifferSource.resolve("dispatcher.go"), snifferSource.resolve("quic_sniffer.go"), trieOverlay)
    inputs.dir(snifferTools)
    outputs.files(snifferOverlay, snifferOutput.resolve("dispatcher.go"), snifferOutput.resolve("quic_sniffer.go"))
    workingDir(snifferTools)
    commandLine("go", "run", "prepare.go", snifferSource.absolutePath,
        trieOverlay.absolutePath, snifferOutput.absolutePath)
}

val tunnelFastTools = file("overlays/tunnel_fast")
val tunnelFastOutput = layout.buildDirectory.dir("generated/tunnel_fast").get().asFile
val tunnelFastOverlay = tunnelFastOutput.resolve("overlay.json")
val prepareTunnelFastOverlay = tasks.register<Exec>("prepareTunnelFastOverlay") {
    dependsOn(prepareSnifferOverlay)
    inputs.files(udpSource.resolve("tunnel.go"), snifferOverlay)
    inputs.dir(tunnelFastTools)
    outputs.files(tunnelFastOverlay, tunnelFastOutput.resolve("tunnel.go"))
    workingDir(tunnelFastTools)
    commandLine("go", "run", "prepare.go", udpSource.absolutePath,
        snifferOverlay.absolutePath, tunnelFastOutput.absolutePath)
}

val singledoSource = file("src/foss/golang/clash/common/singledo")
val singledoTools = file("overlays/singledo")
val singledoOutput = layout.buildDirectory.dir("generated/singledo").get().asFile
val singledoOverlay = singledoOutput.resolve("overlay.json")
val prepareSingledoOverlay = tasks.register<Exec>("prepareSingledoOverlay") {
    dependsOn(prepareTunnelFastOverlay)
    inputs.files(singledoSource.resolve("singledo.go"), tunnelFastOverlay)
    inputs.dir(singledoTools)
    outputs.files(singledoOverlay, singledoOutput.resolve("singledo.go"))
    workingDir(singledoTools)
    commandLine("go", "run", "prepare.go", singledoSource.absolutePath,
        tunnelFastOverlay.absolutePath, singledoOutput.absolutePath)
}

val queueSource = file("src/foss/golang/clash/common/queue")
val queueTools = file("overlays/queue")
val queueOutput = layout.buildDirectory.dir("generated/queue").get().asFile
val queueOverlay = queueOutput.resolve("overlay.json")
val prepareQueueOverlay = tasks.register<Exec>("prepareQueueOverlay") {
    dependsOn(prepareSingledoOverlay)
    inputs.files(queueSource.resolve("queue.go"), singledoOverlay)
    inputs.dir(queueTools)
    outputs.files(queueOverlay, queueOutput.resolve("queue.go"))
    workingDir(queueTools)
    commandLine("go", "run", "prepare.go", queueSource.absolutePath,
        singledoOverlay.absolutePath, queueOutput.absolutePath)
}

val adapterSource = file("src/foss/golang/clash/adapter")
val adapterTools = file("overlays/adapter")
val adapterOutput = layout.buildDirectory.dir("generated/adapter").get().asFile
val adapterOverlay = adapterOutput.resolve("overlay.json")
val prepareAdapterOverlay = tasks.register<Exec>("prepareAdapterOverlay") {
    dependsOn(prepareQueueOverlay)
    inputs.files(adapterSource.resolve("adapter.go"), queueOverlay)
    inputs.dir(adapterTools)
    outputs.files(adapterOverlay, adapterOutput.resolve("adapter.go"))
    workingDir(adapterTools)
    commandLine("go", "run", "prepare.go", adapterSource.absolutePath,
        queueOverlay.absolutePath, adapterOutput.absolutePath)
}

val outboundGroupSource = file("src/foss/golang/clash/adapter/outboundgroup")
val outboundGroupTools = file("overlays/outboundgroup")
val outboundGroupOutput = layout.buildDirectory.dir("generated/outboundgroup").get().asFile
val outboundGroupOverlay = outboundGroupOutput.resolve("overlay.json")
val prepareOutboundGroupOverlay = tasks.register<Exec>("prepareOutboundGroupOverlay") {
    dependsOn(prepareAdapterOverlay)
    inputs.files(
        outboundGroupSource.resolve("groupbase.go"),
        outboundGroupSource.resolve("selector.go"),
        outboundGroupSource.resolve("loadbalance.go"),
        outboundGroupSource.resolve("fallback.go"),
        outboundGroupSource.resolve("urltest.go"),
        adapterOverlay,
    )
    inputs.dir(outboundGroupTools)
    outputs.files(
        outboundGroupOverlay,
        outboundGroupOutput.resolve("groupbase.go"),
        outboundGroupOutput.resolve("selector.go"),
        outboundGroupOutput.resolve("loadbalance.go"),
        outboundGroupOutput.resolve("fallback.go"),
        outboundGroupOutput.resolve("urltest.go"),
    )
    workingDir(outboundGroupTools)
    commandLine("go", "run", "prepare.go", outboundGroupSource.absolutePath,
        adapterOverlay.absolutePath, outboundGroupOutput.absolutePath)
}

val xsyncSource = file("src/foss/golang/clash/common/xsync")
val xsyncTools = file("overlays/xsync")
val xsyncOutput = layout.buildDirectory.dir("generated/xsync").get().asFile
val xsyncOverlay = xsyncOutput.resolve("overlay.json")
val prepareXsyncOverlay = tasks.register<Exec>("prepareXsyncOverlay") {
    dependsOn(prepareOutboundGroupOverlay)
    inputs.files(xsyncSource.resolve("map.go"), outboundGroupOverlay)
    inputs.dir(xsyncTools)
    outputs.files(xsyncOverlay, xsyncOutput.resolve("map.go"))
    workingDir(xsyncTools)
    commandLine("go", "run", "prepare.go", xsyncSource.absolutePath,
        outboundGroupOverlay.absolutePath, xsyncOutput.absolutePath)
}

val resolverSource = file("src/foss/golang/clash/component/resolver")
val resolverTools = file("overlays/resolver")
val resolverOutput = layout.buildDirectory.dir("generated/resolver").get().asFile
val resolverOverlay = resolverOutput.resolve("overlay.json")
val prepareResolverOverlay = tasks.register<Exec>("prepareResolverOverlay") {
    dependsOn(prepareXsyncOverlay)
    inputs.files(resolverSource.resolve("resolver.go"), xsyncOverlay)
    inputs.dir(resolverTools)
    outputs.files(resolverOverlay, resolverOutput.resolve("resolver.go"))
    workingDir(resolverTools)
    commandLine("go", "run", "prepare.go", resolverSource.absolutePath,
        xsyncOverlay.absolutePath, resolverOutput.absolutePath)
}

val dialerSource = file("src/foss/golang/clash/component/dialer")
val dialerTools = file("overlays/dialer")
val dialerOutput = layout.buildDirectory.dir("generated/dialer").get().asFile
val dialerOverlay = dialerOutput.resolve("overlay.json")
val prepareDialerOverlay = tasks.register<Exec>("prepareDialerOverlay") {
    dependsOn(prepareResolverOverlay)
    inputs.files(dialerSource.resolve("dialer.go"), resolverOverlay)
    inputs.dir(dialerTools)
    outputs.files(dialerOverlay, dialerOutput.resolve("dialer.go"))
    workingDir(dialerTools)
    commandLine("go", "run", "prepare.go", dialerSource.absolutePath,
        resolverOverlay.absolutePath, dialerOutput.absolutePath)
}

val kcptunSource = file("src/foss/golang/clash/transport/kcptun")
val kcptunTools = file("overlays/kcptun")
val kcptunOutput = layout.buildDirectory.dir("generated/kcptun").get().asFile
val kcptunOverlay = kcptunOutput.resolve("overlay.json")
val prepareKcptunOverlay = tasks.register<Exec>("prepareKcptunOverlay") {
    dependsOn(prepareDialerOverlay)
    inputs.files(kcptunSource.resolve("client.go"), dialerOverlay)
    inputs.dir(kcptunTools)
    outputs.files(kcptunOverlay, kcptunOutput.resolve("client.go"))
    workingDir(kcptunTools)
    commandLine("go", "run", "prepare.go", kcptunSource.absolutePath,
        dialerOverlay.absolutePath, kcptunOutput.absolutePath)
}

val hysteriaUdpSource = file("src/foss/golang/clash/transport/hysteria/conns/udp")
val hysteriaUdpTools = file("overlays/hysteria_udp")
val hysteriaUdpOutput = layout.buildDirectory.dir("generated/hysteria_udp").get().asFile
val hysteriaUdpOverlay = hysteriaUdpOutput.resolve("overlay.json")
val prepareHysteriaUdpOverlay = tasks.register<Exec>("prepareHysteriaUdpOverlay") {
    dependsOn(prepareKcptunOverlay)
    inputs.files(hysteriaUdpSource.resolve("hop.go"), kcptunOverlay)
    inputs.dir(hysteriaUdpTools)
    outputs.files(hysteriaUdpOverlay, hysteriaUdpOutput.resolve("hop.go"))
    workingDir(hysteriaUdpTools)
    commandLine("go", "run", "prepare.go", hysteriaUdpSource.absolutePath,
        kcptunOverlay.absolutePath, hysteriaUdpOutput.absolutePath)
}

val mmdbSource = file("src/foss/golang/clash/component/mmdb")
val mmdbTools = file("overlays/mmdb")
val mmdbOutput = layout.buildDirectory.dir("generated/mmdb").get().asFile
val mmdbOverlay = mmdbOutput.resolve("overlay.json")
val prepareMmdbOverlay = tasks.register<Exec>("prepareMmdbOverlay") {
    dependsOn(prepareHysteriaUdpOverlay)
    inputs.files(mmdbSource.resolve("reader.go"), hysteriaUdpOverlay)
    inputs.dir(mmdbTools)
    outputs.files(mmdbOverlay, mmdbOutput.resolve("reader.go"))
    workingDir(mmdbTools)
    commandLine("go", "run", "prepare.go", mmdbSource.absolutePath,
        hysteriaUdpOverlay.absolutePath, mmdbOutput.absolutePath)
}

val clashRoot = file("src/foss/golang/clash")
val transportFastTools = file("overlays/transport_fast")
val transportFastOutput = layout.buildDirectory.dir("generated/transport_fast").get().asFile
val transportFastOverlay = transportFastOutput.resolve("overlay.json")
val prepareTransportFastOverlay = tasks.register<Exec>("prepareTransportFastOverlay") {
    dependsOn(prepareMmdbOverlay)
    inputs.files(
        clashRoot.resolve("transport/vless/packet.go"),
        clashRoot.resolve("transport/trojan/trojan.go"),
        clashRoot.resolve("transport/socks5/socks5.go"),
        clashRoot.resolve("transport/vmess/chunk.go"),
        clashRoot.resolve("transport/vmess/aead.go"),
        clashRoot.resolve("transport/shadowsocks/shadowaead/stream.go"),
        clashRoot.resolve("transport/hysteria/core/protocol.go"),
        clashRoot.resolve("transport/shadowsocks/shadowaead/packet.go"),
        clashRoot.resolve("transport/shadowsocks/shadowstream/packet.go"),
        clashRoot.resolve("transport/vless/vision/filter.go"),
        clashRoot.resolve("transport/vless/vision/conn.go"),
        clashRoot.resolve("transport/vless/vision/padding.go"),
        clashRoot.resolve("transport/vmess/conn.go"),
        clashRoot.resolve("transport/vmess/header.go"),
        clashRoot.resolve("common/net/websocket.go"),
        clashRoot.resolve("transport/trusttunnel/protocol.go"),
        clashRoot.resolve("transport/trusttunnel/packet.go"),
        clashRoot.resolve("transport/snell/snell.go"),
        mmdbOverlay,
    )
    inputs.dir(transportFastTools)
    outputs.files(
        transportFastOverlay,
        transportFastOutput.resolve("vless_packet.go"),
        transportFastOutput.resolve("trojan.go"),
        transportFastOutput.resolve("socks5.go"),
        transportFastOutput.resolve("vmess_chunk.go"),
        transportFastOutput.resolve("vmess_aead.go"),
        transportFastOutput.resolve("shadowaead_stream.go"),
        transportFastOutput.resolve("hysteria_protocol.go"),
        transportFastOutput.resolve("shadowaead_packet.go"),
        transportFastOutput.resolve("shadowstream_packet.go"),
        transportFastOutput.resolve("vision_filter.go"),
        transportFastOutput.resolve("vision_conn.go"),
        transportFastOutput.resolve("vision_padding.go"),
        transportFastOutput.resolve("vmess_conn.go"),
        transportFastOutput.resolve("vmess_header.go"),
        transportFastOutput.resolve("common_net_websocket.go"),
        transportFastOutput.resolve("trusttunnel_protocol.go"),
        transportFastOutput.resolve("trusttunnel_packet.go"),
        transportFastOutput.resolve("snell.go"),
    )
    workingDir(transportFastTools)
    commandLine("go", "run", "prepare.go", clashRoot.absolutePath,
        mmdbOverlay.absolutePath, transportFastOutput.absolutePath)
}

val metadataTools = file("overlays/metadata")
val metadataOutput = layout.buildDirectory.dir("generated/metadata").get().asFile
val metadataOverlay = metadataOutput.resolve("overlay.json")
val prepareMetadataOverlay = tasks.register<Exec>("prepareMetadataOverlay") {
    dependsOn(prepareTransportFastOverlay)
    inputs.files(
        clashRoot.resolve("constant/metadata.go"),
        transportFastOverlay,
    )
    inputs.dir(metadataTools)
    outputs.files(
        metadataOverlay,
        metadataOutput.resolve("metadata.go"),
    )
    workingDir(metadataTools)
    commandLine("go", "run", "prepare.go", clashRoot.absolutePath,
        transportFastOverlay.absolutePath, metadataOutput.absolutePath)
}

val tuicTools = file("overlays/tuic")
val tuicOutput = layout.buildDirectory.dir("generated/tuic").get().asFile
val tuicOverlay = tuicOutput.resolve("overlay.json")
val prepareTuicOverlay = tasks.register<Exec>("prepareTuicOverlay") {
    dependsOn(prepareMetadataOverlay)
    inputs.files(
        clashRoot.resolve("transport/tuic/pool_client.go"),
        clashRoot.resolve("transport/tuic/v4/client.go"),
        clashRoot.resolve("transport/tuic/v4/protocol.go"),
        clashRoot.resolve("transport/tuic/v5/client.go"),
        clashRoot.resolve("transport/tuic/v5/protocol.go"),
        metadataOverlay,
    )
    inputs.dir(tuicTools)
    outputs.files(
        tuicOverlay,
        tuicOutput.resolve("pool_client.go"),
        tuicOutput.resolve("v4_client.go"),
        tuicOutput.resolve("v4_protocol.go"),
        tuicOutput.resolve("v5_client.go"),
        tuicOutput.resolve("v5_protocol.go"),
    )
    workingDir(tuicTools)
    commandLine("go", "run", "prepare.go", clashRoot.absolutePath,
        metadataOverlay.absolutePath, tuicOutput.absolutePath)
}

val inboundTools = file("overlays/inbound")
val inboundOutput = layout.buildDirectory.dir("generated/inbound").get().asFile
val inboundOverlay = inboundOutput.resolve("overlay.json")
val prepareInboundOverlay = tasks.register<Exec>("prepareInboundOverlay") {
    dependsOn(prepareTuicOverlay)
    inputs.files(
        clashRoot.resolve("adapter/inbound/util.go"),
        clashRoot.resolve("adapter/inbound/socket.go"),
        clashRoot.resolve("adapter/inbound/packet.go"),
        clashRoot.resolve("adapter/inbound/addition.go"),
        tuicOverlay,
    )
    inputs.dir(inboundTools)
    outputs.files(
        inboundOverlay,
        inboundOutput.resolve("util.go"),
        inboundOutput.resolve("socket.go"),
        inboundOutput.resolve("packet.go"),
        inboundOutput.resolve("addition.go"),
    )
    workingDir(inboundTools)
    commandLine("go", "run", "prepare.go", clashRoot.absolutePath,
        tuicOverlay.absolutePath, inboundOutput.absolutePath)
}

val listenerTools = file("overlays/listener")
val listenerOutput = layout.buildDirectory.dir("generated/listener").get().asFile
val combinedOverlay = listenerOutput.resolve("overlay.json")
val prepareListenerOverlay = tasks.register<Exec>("prepareListenerOverlay") {
    dependsOn(prepareInboundOverlay)
    inputs.files(
        clashRoot.resolve("listener/sing_tun/dns.go"),
        clashRoot.resolve("listener/http/proxy.go"),
        clashRoot.resolve("listener/sing/sing.go"),
        inboundOverlay,
    )
    inputs.dir(listenerTools)
    outputs.files(
        combinedOverlay,
        listenerOutput.resolve("sing_tun_dns.go"),
        listenerOutput.resolve("http_proxy.go"),
        listenerOutput.resolve("sing.go"),
    )
    workingDir(listenerTools)
    commandLine("go", "run", "prepare.go", clashRoot.absolutePath,
        inboundOverlay.absolutePath, listenerOutput.absolutePath)
}

tasks.withType(GolangBuildTask::class.java).configureEach {
    dependsOn(prepareListenerOverlay)
    inputs.dir(golangSource)
    inputs.dir(timerTools)
    inputs.dir(rateTools)
    inputs.dir(healthTools)
    inputs.dir(fakeIpTools)
    inputs.dir(resourceTools)
    inputs.dir(logTools)
    inputs.dir(dnsTools)
    inputs.dir(lruTools)
    inputs.dir(udpTools)
    inputs.dir(trackerTools)
    inputs.dir(rulesTools)
    inputs.dir(trieTools)
    inputs.dir(snifferTools)
    inputs.dir(tunnelFastTools)
    inputs.dir(singledoTools)
    inputs.dir(queueTools)
    inputs.dir(adapterTools)
    inputs.dir(outboundGroupTools)
    inputs.dir(xsyncTools)
    inputs.dir(resolverTools)
    inputs.dir(dialerTools)
    inputs.dir(kcptunTools)
    inputs.dir(hysteriaUdpTools)
    inputs.dir(mmdbTools)
    inputs.dir(transportFastTools)
    inputs.dir(metadataTools)
    inputs.dir(tuicTools)
    inputs.dir(inboundTools)
    inputs.dir(listenerTools)
    inputs.files(
        combinedOverlay,
        timerOutput.resolve("client.go"),
        timerOutput.resolve("session.go"),
        rateOutput.resolve("manager.go"),
        healthOutput.resolve("healthcheck.go"),
        fakeIpOutput.resolve("cachefile.go"),
        resourceOutput.resolve("fetcher.go"),
        logOutput.resolve("log.go"),
        dnsOutput.resolve("resolver.go"),
        dnsOutput.resolve("util.go"),
        dnsOutput.resolve("middleware.go"),
        lruOutput.resolve("lrucache.go"),
        udpOutput.resolve("connection.go"),
        trackerOutput.resolve("tracker.go"),
        rulesOutput.resolve("domain_suffix.go"),
        rulesOutput.resolve("domain_keyword.go"),
        rulesOutput.resolve("domain.go"),
        rulesOutput.resolve("process.go"),
        rulesOutput.resolve("ipcidr.go"),
        rulesOutput.resolve("ipsuffix.go"),
        rulesOutput.resolve("uid.go"),
        rulesOutput.resolve("geosite.go"),
        rulesOutput.resolve("geoip.go"),
        rulesOutput.resolve("ipasn.go"),
        rulesOutput.resolve("domain_wildcard.go"),
        trieOutput.resolve("domain.go"),
        trieOutput.resolve("domain_set.go"),
        snifferOutput.resolve("dispatcher.go"),
        snifferOutput.resolve("quic_sniffer.go"),
        tunnelFastOutput.resolve("tunnel.go"),
        singledoOutput.resolve("singledo.go"),
        queueOutput.resolve("queue.go"),
        adapterOutput.resolve("adapter.go"),
        outboundGroupOutput.resolve("groupbase.go"),
        outboundGroupOutput.resolve("selector.go"),
        outboundGroupOutput.resolve("loadbalance.go"),
        outboundGroupOutput.resolve("fallback.go"),
        outboundGroupOutput.resolve("urltest.go"),
        xsyncOutput.resolve("map.go"),
        resolverOutput.resolve("resolver.go"),
        dialerOutput.resolve("dialer.go"),
        kcptunOutput.resolve("client.go"),
        hysteriaUdpOutput.resolve("hop.go"),
        mmdbOutput.resolve("reader.go"),
        transportFastOutput.resolve("vless_packet.go"),
        transportFastOutput.resolve("trojan.go"),
        transportFastOutput.resolve("socks5.go"),
        transportFastOutput.resolve("vmess_chunk.go"),
        transportFastOutput.resolve("vmess_aead.go"),
        transportFastOutput.resolve("shadowaead_stream.go"),
        transportFastOutput.resolve("hysteria_protocol.go"),
        transportFastOutput.resolve("shadowaead_packet.go"),
        transportFastOutput.resolve("shadowstream_packet.go"),
        transportFastOutput.resolve("vision_filter.go"),
        transportFastOutput.resolve("vision_conn.go"),
        transportFastOutput.resolve("vision_padding.go"),
        transportFastOutput.resolve("vmess_conn.go"),
        transportFastOutput.resolve("vmess_header.go"),
        transportFastOutput.resolve("common_net_websocket.go"),
        metadataOutput.resolve("metadata.go"),
        tuicOutput.resolve("pool_client.go"),
        tuicOutput.resolve("v4_client.go"),
        tuicOutput.resolve("v4_protocol.go"),
        tuicOutput.resolve("v5_client.go"),
        tuicOutput.resolve("v5_protocol.go"),
        inboundOutput.resolve("util.go"),
        inboundOutput.resolve("socket.go"),
        inboundOutput.resolve("packet.go"),
        inboundOutput.resolve("addition.go"),
        listenerOutput.resolve("sing_tun_dns.go"),
        listenerOutput.resolve("http_proxy.go"),
        listenerOutput.resolve("sing.go"),
    )
    val option = "-overlay=${combinedOverlay.absolutePath}"
    doFirst {
        val build = this as GolangBuildTask
        val command = build.commandLine
        check(command.take(2) == listOf("go", "build"))
        build.commandLine(command.take(2) + option + command.drop(2))
        logger.lifecycle("$name uses the Android AnyTLS, traffic, HealthCheck, FakeIP, resource, log, DNS, LRU, UDP, tracker, rules, trie, sniffer, tunnel_fast, singledo, queue, adapter, outboundgroup, xsync, resolver, dialer, kcptun, hysteria_udp, mmdb, transport_fast, metadata, tuic, inbound, and listener overlays")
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