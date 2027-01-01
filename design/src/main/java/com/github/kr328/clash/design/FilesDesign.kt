package com.github.kr328.clash.design

import android.app.Dialog
import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.core.widget.NestedScrollView
import com.github.kr328.clash.design.adapter.FileAdapter
import com.github.kr328.clash.design.databinding.DesignFilesBinding
import com.github.kr328.clash.design.databinding.DialogFilesMenuBinding
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.dialog.requestModelTextInput
import com.github.kr328.clash.design.model.File
import com.github.kr328.clash.design.util.*
import com.github.kr328.clash.design.view.DashboardSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class FilesDesign(context: Context) : Design<FilesDesign.Request>(context) {
    sealed class Request {
        data class OpenFile(val file: File) : Request()
        data class OpenDirectory(val file: File) : Request()
        data class RenameFile(val file: File) : Request()
        data class DeleteFile(val file: File) : Request()
        data class ImportFile(val file: File?) : Request()
        data class ExportFile(val file: File) : Request()

        object PopStack : Request()
    }

    private val binding = DesignFilesBinding
        .inflate(context.layoutInflater, context.root, false)
    private val adapter = FileAdapter(context, this::requestOpen, this::requestMore, this::hasActions)

    override val root: View
        get() = binding.root

    var configurationEditable: Boolean
        get() = binding.configurationEditable
        set(value) {
            binding.configurationEditable = value
            adapter.updateActions()
        }

    suspend fun swapFiles(files: List<File>, currentInBaseDir: Boolean) {
        withContext(Dispatchers.Main.immediate) {
            adapter.patchDataSet(adapter::files, files, id = File::id)
            if (binding.currentInBaseDir != currentInBaseDir) {
                binding.currentInBaseDir = currentInBaseDir
                adapter.updateActions()
            }
        }
    }

    fun updateElapsed() {
        adapter.updateElapsed()
    }

    suspend fun requestFileName(name: String): String {
        return context.requestModelTextInput(
            initial = name,
            title = context.getText(R.string.file_name),
            hint = context.getText(R.string.file_name),
            error = context.getText(R.string.invalid_file_name),
            validator = ValidatorFileName,
        )
    }

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)

        binding.mainList.recyclerList.also {
            it.applyLinearAdapter(context, adapter)
            it.bindAppBarElevation(binding.activityBarLayout)
        }
    }

    private fun requestOpen(file: File) {
        if (file.isDirectory) {
            requests.trySend(Request.OpenDirectory(file))
        } else {
            requests.trySend(Request.OpenFile(file))
        }
    }

    fun requestRename(dialog: Dialog, file: File) {
        requests.trySend(Request.RenameFile(file))

        dialog.dismiss()
    }

    fun requestImport(dialog: Dialog, file: File) {
        requests.trySend(Request.ImportFile(file))

        dialog.dismiss()
    }

    fun requestExport(dialog: Dialog, file: File) {
        requests.trySend(Request.ExportFile(file))

        dialog.dismiss()
    }

    fun requestDelete(dialog: Dialog, file: File) {
        requests.trySend(Request.DeleteFile(file))

        dialog.dismiss()
    }

    fun requestNew() {
        requests.trySend(Request.ImportFile(null))
    }

    // At the root only import and export can be available. Do not open an empty sheet.
    private fun hasActions(file: File) = !binding.currentInBaseDir ||
            (!file.isDirectory && (configurationEditable || file.size > 0))

    private fun requestMore(file: File) {
        if (!hasActions(file)) return
        val dialog = AppBottomSheetDialog(context, startExpanded = false)

        val binding = DialogFilesMenuBinding.inflate(context.layoutInflater)

        binding.master = this
        binding.self = dialog
        binding.file = file
        binding.currentInBase = this.binding.currentInBaseDir
        binding.configurationEditable = this.binding.configurationEditable

        val sheet = DashboardSheet(context, file.name, { dialog.dismiss() }, headerGapDp = 4)
        sheet.addView(NestedScrollView(context).apply { addView(binding.root) },
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setDashboardContent(sheet)
        dialog.show()
    }
}
