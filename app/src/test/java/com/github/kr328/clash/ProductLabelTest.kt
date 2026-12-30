package com.github.kr328.clash

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.github.kr328.clash.design.R as DesignR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], application = Application::class)
class ProductLabelTest {
    private val name = "Clash Meta Sigma"

    @Test fun launcherServiceAndQuickSettingsResolveTheSameProductName() {
        val app = RuntimeEnvironment.getApplication()
        val pm = app.packageManager
        assertEquals(name, pm.getApplicationLabel(app.applicationInfo).toString())
        val launch = checkNotNull(pm.getLaunchIntentForPackage(app.packageName)?.component)
        assertEquals(name, pm.getActivityInfo(launch, 0).loadLabel(pm).toString())
        val alias = ComponentName(app, "com.github.kr328.clash.MainActivityAlias")
        assertEquals(name, pm.getActivityInfo(alias, 0).loadLabel(pm).toString())
        val main = ComponentName(app, "com.github.kr328.clash.MainActivity")
        assertEquals(name, pm.getActivityInfo(main, 0).loadLabel(pm).toString())
        for (service in listOf("TileService", "service.ClashService", "service.TunService")) {
            val component = ComponentName(app, "com.github.kr328.clash.$service")
            assertEquals(name, pm.getServiceInfo(component, 0).loadLabel(pm).toString())
        }
    }

    @Test fun recentsLabelSurvivesSecondaryPageTitleAndRestore() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        for (title in listOf(activity.packageName, "Requests")) {
            activity.title = title
            activity.applyProductTaskLabel()
            val task = ReflectionHelpers.getField<ActivityManager.TaskDescription>(activity, "mTaskDescription")
            assertEquals(name, task.label)
            assertEquals(title, activity.title)
        }
        controller.pause().stop().destroy()
    }

    @Test fun localizationsCannotOverrideEitherFlavorOrRelabelTheUpstreamLink() {
        val app = RuntimeEnvironment.getApplication()
        for (tag in listOf("en", "ja-JP", "ko-KR", "ru", "vi", "zh", "zh-HK", "zh-TW")) {
            val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            val context = ContextThemeWrapper(app.createConfigurationContext(config), DesignR.style.AppThemeLight)
            for (label in listOf(DesignR.string.application_name_alpha, DesignR.string.launch_name_alpha,
                DesignR.string.application_name_meta, DesignR.string.launch_name_meta)) {
                assertEquals(tag, name, context.getString(label))
            }
            assertTrue(context.getString(DesignR.string.tips_help).contains(name))
            assertTrue(context.getString(DesignR.string.clash_meta_for_android) != name)
            val about = LayoutInflater.from(context).inflate(DesignR.layout.design_about, null)
            assertTrue(tag, containsLabel(about))
        }
    }

    private fun containsLabel(view: View): Boolean = when (view) {
        is TextView -> view.text.toString() == name
        is ViewGroup -> (0 until view.childCount).any { containsLabel(view.getChildAt(it)) }
        else -> false
    }
}
