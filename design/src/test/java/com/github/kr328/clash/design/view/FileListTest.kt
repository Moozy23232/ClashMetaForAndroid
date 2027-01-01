package com.github.kr328.clash.design.view

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.design.FilesDesign
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.model.File
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [29, 35], qualifiers = "w390dp-h844dp-mdpi")
class FileListTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private lateinit var screen: FilesDesign
    private val root get() = screen.root
    private val list get() = all(root).filterIsInstance<RecyclerView>().single()
    private val directory = File("root/folder", "folder", 0, 0, true)
    private val config = File("root/config.yaml", "config.yaml", 4096, 0, false)
    private val empty = File("root/empty", "empty.yaml", 0, 0, false)

    @After fun close() {
        if (::screen.isInitialized) screen.cancel()
        controller.pause().stop().destroy()
    }

    private fun all(v: View): List<View> = if (v is ViewGroup)
        listOf(v) + (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else listOf(v)
    private fun <T : View> View.child(id: Int) = checkNotNull(findViewById<T>(id))

    private fun flush() = shadowOf(Looper.getMainLooper()).idleFor(200, TimeUnit.MILLISECONDS)

    private fun open() {
        activity.applicationInfo.flags = activity.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_SUPPORTS_RTL
        activity.setTheme(R.style.AppThemeDark)
        activity.setTitle(R.string.files)
        screen = FilesDesign(activity)
        activity.setContentView(root)
        flush()
    }

    private fun render(items: List<File>, base: Boolean = false) {
        val swap = screen.launch { screen.swapFiles(items, base) }
        for (attempt in 0 until 200) {
            flush()
            if (swap.isCompleted) break
            Thread.sleep(5)
        }
        assertTrue(swap.isCompleted && !swap.isCancelled)
        flush()
    }

    private fun row(index: Int) = checkNotNull(list.findViewHolderForAdapterPosition(index)).itemView
    private fun menu(index: Int) = row(index).child<View>(R.id.menu_view)
    private fun next() = screen.requests.tryReceive().getOrThrow()

    @Test fun fileAndDirectoryUseTheirOriginalActionsAndNewIsNotAvailableAtRoot() {
        open()
        screen.configurationEditable = false
        render(listOf(directory, config, empty), base = true)
        assertEquals(View.GONE, root.child<View>(R.id.new_view).visibility)
        assertEquals(View.GONE, menu(0).visibility)
        assertEquals(View.VISIBLE, menu(1).visibility)
        assertEquals(View.GONE, menu(2).visibility)
        assertTrue(menu(1).width >= 48 && menu(1).height >= 48)
        assertTrue(menu(1).contentDescription.contains(config.name))
        assertTrue(row(1).child<TextView>(R.id.summary_view).text.contains("—"))
        row(1).performClick()
        assertEquals(FilesDesign.Request.OpenFile(config), next())
        row(0).performClick()
        assertEquals(FilesDesign.Request.OpenDirectory(directory), next())

        render(listOf(directory, config, empty))
        assertTrue((0..2).all { menu(it).visibility == View.VISIBLE })
        val create = root.child<View>(R.id.new_view)
        assertEquals(View.VISIBLE, create.visibility)
        if (android.os.Build.VERSION.SDK_INT == 35) System.getProperty("cmfa.screenshotDir")?.let { dir ->
            val bmp = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            val typed = android.util.TypedValue()
            if (activity.theme.resolveAttribute(android.R.attr.colorBackground, typed, true)) {
                canvas.drawColor(typed.data)
            } else {
                canvas.drawColor(0xFF141218.toInt())
            }
            root.draw(canvas)
            java.io.File(dir, "files_dark_ltr.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            val rtlScreen = FilesDesign(activity)
            try {
                rtlScreen.configurationEditable = true
                rtlScreen.root.layoutDirection = View.LAYOUT_DIRECTION_RTL
                activity.setContentView(rtlScreen.root)
                val swap = rtlScreen.launch { rtlScreen.swapFiles(listOf(directory, config, empty), false) }
                for (attempt in 0 until 200) {
                    flush()
                    if (swap.isCompleted) break
                    Thread.sleep(5)
                }
                assertTrue(swap.isCompleted && !swap.isCancelled)
                flush()
                rtlScreen.root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(844, View.MeasureSpec.EXACTLY))
                rtlScreen.root.layout(0, 0, 390, 844)
                val rtlBmp = android.graphics.Bitmap.createBitmap(390, 844, android.graphics.Bitmap.Config.ARGB_8888)
                val rtlCanvas = android.graphics.Canvas(rtlBmp)
                if (activity.theme.resolveAttribute(android.R.attr.colorBackground, typed, true)) {
                    rtlCanvas.drawColor(typed.data)
                } else {
                    rtlCanvas.drawColor(0xFF141218.toInt())
                }
                rtlScreen.root.draw(rtlCanvas)
                java.io.File(dir, "files_dark_rtl.png").outputStream().use { rtlBmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                rtlBmp.recycle()
            } finally {
                rtlScreen.cancel()
                activity.setContentView(root)
                flush()
            }
        }
        create.performClick()
        assertEquals(FilesDesign.Request.ImportFile(null), next())
    }

    @Test fun sheetOnlyOffersActionsAllowedByScopeAndFileType() {
        open()
        val labels = listOf(R.string.import_, R.string.export, R.string.rename, R.string.delete)
        fun show(index: Int, file: File, expected: List<Int>): Dialog {
            menu(index).performClick()
            flush()
            val dialog = checkNotNull(ShadowDialog.getLatestDialog())
            val texts = all(dialog.window!!.decorView).filterIsInstance<TextView>().filter { it.isShown }
            assertTrue(texts.any { it.text.toString() == file.name })
            val allowed = labels.filter { label -> texts.any { it.text.toString() == activity.getString(label) } }
            assertEquals(expected, allowed)
            return dialog
        }
        fun choose(dialog: Dialog, action: Int) {
            val item = all(dialog.window!!.decorView).filterIsInstance<TextView>()
                .single { it.isShown && it.text.toString() == activity.getString(action) }
            assertTrue(item.height >= 48)
            item.performClick()
            flush()
            assertFalse(dialog.isShowing)
        }

        screen.configurationEditable = false
        render(listOf(config, empty), base = true)
        choose(show(0, config, listOf(R.string.export)), R.string.export)
        assertEquals(FilesDesign.Request.ExportFile(config), next())
        screen.configurationEditable = true
        choose(show(1, empty, listOf(R.string.import_)), R.string.import_)
        assertEquals(FilesDesign.Request.ImportFile(empty), next())
        render(listOf(directory, config))
        choose(show(0, directory, labels.drop(2)), R.string.rename)
        assertEquals(FilesDesign.Request.RenameFile(directory), next())
        choose(show(1, config, labels), R.string.delete)
        assertEquals(FilesDesign.Request.DeleteFile(config), next())
    }

    @Test fun singleDocumentChangesDoNotRebindTheDirectoryAndRecycledRowsUseCurrentIds() {
        open()
        val files = List(500) { File("folder/$it", "Example $it.yaml", it + 1L, 1L, false) }
        render(files)
        assertTrue(list.childCount in 1..20)
        val changes = mutableListOf<String>()
        list.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() = fail("Unexpected full refresh")
            override fun onItemRangeChanged(start: Int, count: Int, payload: Any?) {
                changes.add("edit $start $count")
            }
            override fun onItemRangeInserted(start: Int, count: Int) {
                changes.add("add $start $count")
            }
            override fun onItemRangeRemoved(start: Int, count: Int) {
                changes.add("remove $start $count")
            }
        })
        val edited = files.toMutableList().apply { set(2, get(2).copy(size = 8192)) }
        render(edited)
        render(edited + empty)
        render(edited + empty)
        assertEquals(listOf("edit 2 1", "add 500 1"), changes)
        row(2).performClick()
        assertEquals(FilesDesign.Request.OpenFile(edited[2]), next())
        list.scrollToPosition(350)
        flush()
        row(350).performClick()
        assertEquals(FilesDesign.Request.OpenFile(files[350]), next())
        render(emptyList())
        assertEquals(0, list.adapter!!.itemCount)
    }
}
