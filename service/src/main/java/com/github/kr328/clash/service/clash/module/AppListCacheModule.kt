package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Intent
import android.content.pm.PackageInfo
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/** Preserve PackageManager order and the first UID for each shared name. */
internal fun installedAppNames(packages: List<PackageInfo>): List<Pair<Int, String>> {
    val names = LinkedHashMap<String, Pair<Int, String>>(packages.size)
    for (info in packages) {
        val uid = info.applicationInfo?.uid ?: continue
        val key = info.sharedUserId?.takeIf { it.isNotBlank() } ?: info.packageName
        val first = names[key]
        when {
            // An app alone in its shared UID group still uses its package name.
            first == null -> names[key] = uid to info.packageName
            first.second != key -> names[key] = first.first to key
        }
    }
    return names.values.toList()
}

class AppListCacheModule(
    service: Service,
    private val notifyApps: (List<Pair<Int, String>>) -> Unit = { Clash.notifyInstalledAppsChanged(it) },
    private val settle: suspend () -> Unit = { delay(TimeUnit.SECONDS.toMillis(10)) },
) : Module<Unit>(service) {
    private fun reload() {
        val packages = installedAppNames(service.packageManager.getInstalledPackages(0))
        notifyApps(packages)
        Log.d("Installed ${packages.size} packages cached")
    }

    override suspend fun run() {
        val packageChanged = receiveBroadcast(false, Channel.CONFLATED) {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }

        while (true) {
            reload()
            packageChanged.receive()
            settle()
            // The upcoming scan covers all events already queued during the fixed wait.
            // Drain before scanning so a change *during* the scan still triggers a new one.
            packageChanged.tryReceive()
        }
    }
}
