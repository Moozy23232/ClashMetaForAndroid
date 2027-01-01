package com.github.kr328.clash.util

import android.app.Application
import android.os.Bundle
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import com.github.kr328.clash.BuildConfig
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.view.UpdateSheet
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w390dp-h820dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpdateDialogTest {
    class Host : FragmentActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppThemeLight)
            super.onCreate(savedInstanceState)
        }
    }

    @Test fun manualEntryUsesOneRetainedSessionAndCancelAllowsANewOne() {
        // This exercises the real ineligible build path without a remote check.
        assumeTrue(BuildConfig.DEBUG || BuildConfig.FLAVOR != "alpha")
        val ctl = Robolectric.buildActivity(Host::class.java).setup()
        val main = shadowOf(Looper.getMainLooper())
        fun current() = ctl.get().supportFragmentManager.fragments.single() as UpdateDialog
        fun session() = ViewModelProvider(current())[AppUpdater.Session::class.java]
        try {
            repeat(2) { AppUpdater.manualCheck(ctl.get()) }
            main.idle()
            assertTrue(current().dialog is AppBottomSheetDialog)
            val original = session()
            assertTrue(original.steps.value is UpdateSheet.Step.Notice)
            ctl.recreate()
            main.idle()
            assertSame(original, session())
            assertTrue(current().requireDialog().isShowing)
            current().requireDialog().cancel()
            main.idle()
            assertTrue(ctl.get().supportFragmentManager.fragments.isEmpty())
            AppUpdater.manualCheck(ctl.get())
            assertNotSame(original, session())
            assertNull(shadowOf(ctl.get()).nextStartedActivity)
        } finally {
            ctl.pause().stop().destroy()
        }
    }
}
