package com.github.kr328.clash.util

import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.FileProvider
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModelProvider
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.view.UpdateSheet
import com.github.kr328.clash.design.view.UpdateSheet.Action
import com.github.kr328.clash.design.view.UpdateSheet.Step
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Only manual checks create a dialog. Android owns the permission and installer screens. */
class UpdateDialog : DialogFragment() {
    private lateinit var session: AppUpdater.Session
    private var sheet: UpdateSheet? = null
    private var binding: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        session = ViewModelProvider(this)[AppUpdater.Session::class.java]
        // Configuration changes retain the session. A process restore must
        // not silently start a second download or open the installer.
        if (savedInstanceState == null) session.check()
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val content = UpdateSheet(context, AppUpdater.versionLabel(), AppUpdater.buildInfoText(context), ::handle)
        sheet = content
        content.render(session.steps.value)
        return AppBottomSheetDialog(context).apply { setDashboardContent(content) }
    }

    override fun onStart() {
        super.onStart()
        binding = CoroutineScope(Dispatchers.Main.immediate).launch {
            session.steps.collect { step ->
                sheet?.render(step)
                if (step is Step.Verified) openInstaller()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        session.resumePermission()
        if (session.steps.value is Step.Verified) openInstaller()
    }

    override fun onStop() {
        binding?.cancel()
        binding = null
        super.onStop()
    }

    override fun onDestroyView() {
        sheet = null
        super.onDestroyView()
    }

    override fun onCancel(dialog: DialogInterface) {
        session.cancel()
        super.onCancel(dialog)
    }

    private fun handle(action: Action) {
        if (!isResumed || isStateSaved) return
        when (action) {
            Action.Close, Action.Skip -> {
                if (action == Action.Skip) session.skip()
                session.cancel()
                dismiss()
            }
            Action.Check -> session.check()
            Action.Download -> session.proceed()
            Action.Settings -> try {
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${requireContext().packageName}")))
            } catch (_: Exception) {
                session.settingsUnavailable()
            }
            Action.Install -> openInstaller()
            Action.Releases -> try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AlphaUpdates.RELEASE)))
            } catch (_: Exception) {
                session.noBrowser()
            }
        }
    }

    private fun openInstaller() {
        if (!isResumed || isStateSaved || dialog?.isShowing != true) return
        val host = activity ?: return
        if (host.isFinishing || host.isDestroyed) return
        session.handoff { file ->
            val uri = FileProvider.getUriForFile(host, "${host.packageName}.fileprovider", file)
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }
}
