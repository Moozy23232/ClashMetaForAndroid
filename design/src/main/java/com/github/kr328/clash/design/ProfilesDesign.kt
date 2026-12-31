package com.github.kr328.clash.design

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.GridLayoutManager
import com.github.kr328.clash.design.adapter.ProfileAdapter
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.view.DashboardSheet
import com.github.kr328.clash.design.view.ProfileOrderSheet
import com.github.kr328.clash.design.view.dp
import com.github.kr328.clash.design.view.inDisplayOrder
import com.github.kr328.clash.design.view.profileColumns
import com.github.kr328.clash.design.databinding.DesignProfilesBinding
import com.github.kr328.clash.design.databinding.DialogProfilesMenuBinding
import com.github.kr328.clash.design.databinding.DialogProfileQrCodeBinding
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.design.util.*
import com.github.kr328.clash.service.model.Profile
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

class ProfilesDesign(context: Context) : Design<ProfilesDesign.Request>(context) {
    sealed class Request {
        object UpdateAll : Request()
        object Create : Request()
        data class Active(val profile: Profile) : Request()
        data class Update(val profile: Profile) : Request()
        data class Edit(val profile: Profile) : Request()
        data class Duplicate(val profile: Profile) : Request()
        data class ShareQrCode(val profile: Profile) : Request()
        data class Delete(val profile: Profile) : Request()
    }

    private val binding = DesignProfilesBinding
        .inflate(context.layoutInflater, context.root, false)
    private val adapter = ProfileAdapter(this::requestActive, this::showMenu)
    private val store = UiStore(context)
    private var loaded = emptyList<Profile>()
    private var submittedOrder: String? = null
    private var revision = 0L
    private var revealed = false

    private var allUpdating: Boolean
        get() = adapter.states.allUpdating
        set(value) {
            adapter.states.allUpdating = value
        }
    private val rotateAnimation : Animation = AnimationUtils.loadAnimation(context, R.anim.rotate_infinite)

    override val root: View
        get() = binding.root

    suspend fun patchProfiles(profiles: List<Profile>) {
        withContext(Dispatchers.Main.immediate) {
            val ticket = ++revision
            val previous = loaded
            val order = store.profileOrder
            val sameOrder = order == submittedOrder
            // Compare the last submission, not the last committed diff. During A → B → A
            // the adapter can still be displaying A while B is being diffed.
            val next = withContext(Dispatchers.Default) {
                if (sameOrder && previous == profiles) null else {
                    // Profile.download is mutable. Keep adapter snapshots independent of callers.
                    val snapshot = profiles.map { it.copy() }
                    snapshot to snapshot.inDisplayOrder(order)
                }
            }
            if (ticket != revision) return@withContext
            // The user can save a custom order while the background comparison runs.
            val current = store.profileOrder
            if (next == null && current == submittedOrder) {
                updateElapsed()
                return@withContext
            }
            if (next != null) loaded = next.first
            val data = if (next != null && current == order) next.second else loaded.inDisplayOrder(current)
            showProfiles(data, current)
        }
    }

    private fun showProfiles(data: List<Profile>, order: String) {
        submittedOrder = order
        adapter.submitList(data) {
            binding.emptyView.visibility = if (data.isEmpty()) View.VISIBLE else View.GONE
            binding.mainList.recyclerList.visibility = if (data.isEmpty()) View.GONE else View.VISIBLE
            binding.addView.visibility = if (data.isEmpty()) View.GONE else View.VISIBLE
            binding.sortView.visibility = if (data.size >= 2) View.VISIBLE else View.GONE
            val updatable = data.any { it.imported && it.type != Profile.Type.File }
            binding.updateView.visibility = if (updatable) View.VISIBLE else View.GONE
            if (!revealed && data.isNotEmpty()) {
                revealed = true
                val active = data.indexOfFirst { it.active }
                if (active > 0) binding.mainList.recyclerList.scrollToPosition(active)
            }
        }
    }

    suspend fun requestSave(profile: Profile) {
        showToast(R.string.active_unsaved_tips, ToastDuration.Long) {
            setAction(R.string.edit) {
                requests.trySend(Request.Edit(profile))
            }
        }
    }

    /** Embedded as a shell tab page: fixed title, no back arrow. */
    fun setTabTitle() {
        binding.activityBarLayout.applyTabTitle(context, R.string.profiles)
    }

    fun updateElapsed() {
        adapter.updateElapsed(binding.mainList.recyclerList)
    }

    init {
        binding.self = this

        binding.activityBarLayout.applyFrom(context)

        binding.mainList.recyclerList.also { list ->
            list.bindAppBarElevation(binding.activityBarLayout)
            list.setPaddingRelative(context.dp(10), list.paddingTop, context.dp(10), list.paddingBottom)
            val grid = GridLayoutManager(context, 1)
            list.layoutManager = grid
            list.adapter = adapter
            list.itemAnimator = null
            list.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val available = right - left - list.paddingLeft - list.paddingRight
                val count = context.profileColumns(available)
                if (grid.spanCount != count) grid.spanCount = count
            }
        }
    }

    fun requestSort() {
        if (adapter.itemCount < 2) return
        val dialog = AppBottomSheetDialog(context, startExpanded = false)
        val sheet = ProfileOrderSheet(context, adapter.currentList, { dialog.dismiss() }) { ids ->
            // The service may have added, deleted or refreshed profiles while the sheet was open.
            val sorted = loaded.inDisplayOrder(ids.joinToString(","))
            val order = sorted.joinToString(",") { it.uuid.toString() }
            store.profileOrder = order
            showProfiles(sorted, order)
            dialog.dismiss()
        }
        dialog.setDashboardContent(sheet)
        dialog.show()
    }

    private fun showMenu(profile: Profile) {
        val dialog = AppBottomSheetDialog(context, startExpanded = false)

        val binding = DialogProfilesMenuBinding
            .inflate(context.layoutInflater, dialog.window?.decorView as ViewGroup?, false)

        binding.master = this
        binding.self = dialog
        binding.profile = profile

        val sheet = DashboardSheet(context, profile.name, { dialog.dismiss() }, headerGapDp = 4)
        sheet.addView(NestedScrollView(context).apply { addView(binding.root) },
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        dialog.setDashboardContent(sheet)
        dialog.show()
    }

    fun requestUpdateAll() {
        if (allUpdating) return
        allUpdating = true
        changeUpdateAllButtonStatus()
        requests.trySend(Request.UpdateAll)
    }

    fun finishUpdateAll() {
        allUpdating = false
        changeUpdateAllButtonStatus()
    }

    fun requestCreate() {
        requests.trySend(Request.Create)
    }

    private fun requestActive(profile: Profile) {
        requests.trySend(Request.Active(profile))
    }

    fun requestUpdate(dialog: Dialog, profile: Profile) {
        requests.trySend(Request.Update(profile))

        dialog.dismiss()
    }

    fun requestEdit(dialog: Dialog, profile: Profile) {
        requests.trySend(Request.Edit(profile))

        dialog.dismiss()
    }

    fun requestDuplicate(dialog: Dialog, profile: Profile) {
        requests.trySend(Request.Duplicate(profile))

        dialog.dismiss()
    }

    fun requestDelete(dialog: Dialog, profile: Profile) {
        dialog.dismiss()
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.profiles_delete, profile.name))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                loaded.firstOrNull { it.uuid == profile.uuid }?.let { requests.trySend(Request.Delete(it)) }
            }.show()
    }

    fun requestShareQrCode(dialog: Dialog, profile: Profile) {
        requests.trySend(Request.ShareQrCode(profile))

        dialog.dismiss()
    }

    suspend fun showProfileQrCode(profile: Profile) {
        if (profile.type != Profile.Type.Url || profile.source.isBlank()) return

        val bitmap = try {
            withContext(Dispatchers.Default) {
                val matrix = QRCodeWriter().encode(
                    profile.source, BarcodeFormat.QR_CODE, 768, 768,
                    mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")
                )
                val pixels = IntArray(matrix.width * matrix.height) { index ->
                    if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
                }
                Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            }
        } catch (_: WriterException) {
            showToast(R.string.qr_code_generation_failed, ToastDuration.Long)
            return
        }

        withContext(Dispatchers.Main.immediate) {
            val binding = DialogProfileQrCodeBinding.inflate(context.layoutInflater)
            binding.qrCode.setImageBitmap(bitmap)

            suspendCancellableCoroutine<Unit> { continuation ->
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.share_qr_code)
                    .setView(binding.root)
                    .setPositiveButton(R.string.close) { _, _ -> }
                    .setOnDismissListener {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                    .show()

                continuation.invokeOnCancellation { dialog.dismiss() }
            }
        }
    }

    private fun changeUpdateAllButtonStatus() {
        if (allUpdating) {
            binding.updateView.startAnimation(rotateAnimation)
        } else {
            binding.updateView.clearAnimation()
        }
    }
}
