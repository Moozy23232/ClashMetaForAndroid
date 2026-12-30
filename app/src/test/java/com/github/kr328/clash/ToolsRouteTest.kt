package com.github.kr328.clash

import android.app.Activity
import android.app.Application
import android.os.Build
import android.provider.Settings
import com.github.kr328.clash.design.AppSettingsDesign
import com.github.kr328.clash.design.SettingsDesign.Request
import com.github.kr328.clash.service.clash.module.StaticNotificationModule
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 31, 35], application = Application::class)
class ToolsRouteTest {
    @Test fun routesUseOriginalActivitiesAndKeepDnsFocusScoped() {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = host.get()
        try {
            val targets = mapOf(
                Request.StartNetwork to NetworkSettingsActivity::class.java,
                Request.StartDns to OverrideSettingsActivity::class.java,
                Request.StartOverride to OverrideSettingsActivity::class.java,
                Request.StartMetaFeature to MetaFeatureSettingsActivity::class.java,
                Request.StartApp to AppSettingsActivity::class.java,
                Request.StartAccess to AccessControlActivity::class.java,
                Request.OpenHelp to HelpActivity::class.java,
                Request.OpenRequests to RequestsActivity::class.java,
                Request.OpenLogs to LogsActivity::class.java,
                Request.OpenProviders to ProvidersActivity::class.java,
            )
            for ((request, target) in targets) {
                activity.startActivity(checkNotNull(toolDestination(activity, request, false)))
                val next = shadowOf(activity).nextStartedActivity
                assertEquals(target.name, next.component!!.className)
                assertEquals(request == Request.StartDns,
                    next.getBooleanExtra(OverrideSettingsActivity.EXTRA_FOCUS_DNS, false))
            }
            val logs = toolDestination(activity, Request.OpenLogs, true)
            assertEquals(LogcatActivity::class.java.name, logs?.component?.className)
            val locale = toolDestination(activity, Request.OpenLanguage, false)
            if (Build.VERSION.SDK_INT >= 33) {
                assertEquals(Settings.ACTION_APP_LOCALE_SETTINGS, locale?.action)
                assertEquals("package:${activity.packageName}", locale?.dataString)
            } else assertNull(locale)
            AppSettingsDesign.openNotificationSettings(activity)
            val notification = shadowOf(activity).nextStartedActivity
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, notification.action)
            assertEquals(StaticNotificationModule.CHANNEL_ID, notification.getStringExtra(Settings.EXTRA_CHANNEL_ID))
            assertEquals(activity.packageName, notification.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        } finally {
            host.pause().stop().destroy()
        }
    }
}
