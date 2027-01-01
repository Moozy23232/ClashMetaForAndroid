package com.github.kr328.clash.service

import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Looper
import com.github.kr328.clash.service.clash.module.AppListCacheModule
import com.github.kr328.clash.service.clash.module.installedAppNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35])
class InstalledAppsTest {
    class TestService : Service() {
        override fun onBind(intent: Intent?) = null
    }

    private fun pkg(name: String, number: Int?, shared: String? = null) = PackageInfo().apply {
        packageName = name
        sharedUserId = shared
        applicationInfo = number?.let { ApplicationInfo().apply { uid = it } }
    }

    @Test fun preservesOrderSingletonsAndSharedGroups() {
        val list = listOf(
            pkg("ignored", null, "one"),
            pkg("first", 10001, "one"),
            pkg("second", 10002, "team"),
            pkg("third", 10003, " "),
            pkg("fourth", 10002, "team"),
            pkg("fifth", 10004),
        )
        assertEquals(listOf(10001 to "first", 10002 to "team", 10003 to "third", 10004 to "fifth"),
            installedAppNames(list))
        assertTrue(installedAppNames(emptyList()).isEmpty())
    }

    @Test fun packageBurstUsesOneFixedWindowAndKeepsLaterChanges() = runBlocking {
        val host = Robolectric.buildService(TestService::class.java).create()
        val service = host.get()
        val release = Channel<Unit>()
        var reads = 0
        var windows = 0
        fun changed(action: String) {
            service.sendBroadcast(Intent(action, Uri.parse("package:com.example.fixture")))
            shadowOf(Looper.getMainLooper()).idle()
        }
        val module = AppListCacheModule(service, notifyApps = {
            reads++
            if (reads == 3) changed(Intent.ACTION_PACKAGE_REMOVED)
        }, settle = {
            windows++
            release.receive()
        })
        val runner = launch(Dispatchers.Unconfined) { module.execute() }
        try {
            assertEquals(1, reads)
            repeat(12) {
                changed(Intent.ACTION_PACKAGE_REMOVED)
                changed(Intent.ACTION_PACKAGE_ADDED)
            }
            assertEquals(1, windows)
            assertEquals(1, reads)
            assertTrue(release.trySend(Unit).isSuccess)
            assertEquals(2, reads)
            assertEquals(1, windows)
            changed(Intent.ACTION_PACKAGE_ADDED)
            assertEquals(2, windows)
            assertTrue(release.trySend(Unit).isSuccess)
            assertEquals(3, reads)
            // A change during the snapshot must survive the drain.
            assertEquals(3, windows)
            assertTrue(release.trySend(Unit).isSuccess)
            assertEquals(4, reads)
            changed(Intent.ACTION_PACKAGE_REMOVED)
            assertEquals(4, windows)
        } finally {
            runner.cancelAndJoin()
            host.destroy()
        }
        assertFalse(release.trySend(Unit).isSuccess)
        assertEquals(4, reads)
    }
}
