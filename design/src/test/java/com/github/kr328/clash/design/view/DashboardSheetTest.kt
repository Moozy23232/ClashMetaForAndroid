package com.github.kr328.clash.design.view

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.R
import com.github.kr328.clash.design.component.ProxyView
import com.github.kr328.clash.design.dialog.AppBottomSheetDialog
import com.github.kr328.clash.design.util.resolveThemedColor
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowApplication

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29, 31, 35], qualifiers = "w720dp-h880dp-mdpi")
class DashboardSheetTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()

    @org.junit.After fun tearDown() { controller.pause().stop().destroy() }
    private val profile = QuickProfile("Example", "URL", "2026-01-02", "2026-12-31",
        "4.2 GiB / 50 GiB", 84, true, 7, 105, 1420, 3)
    private val group = QuickGroup("Example", "Zone 1", true, List(28) {
        Proxy("Zone $it", "Zone $it", "Example", "Example", 25 + it, false)
    })

    private fun View.views(): List<View> = buildList {
        add(this@views)
        if (this@views is ViewGroup) for (i in 0 until childCount) addAll(getChildAt(i).views())
    }

    private fun View.button(label: Int) = views().first { it.contentDescription == context.getString(label) }
    private fun View.place(width: Int = 360, height: Int = 830) {
        shadowOf(Looper.getMainLooper()).idle()
        repeat(2) {
            measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    private fun theme(dark: Boolean = false, scale: Float = 1f): Context {
        activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val base = activity.createConfigurationContext(Configuration(activity.resources.configuration).apply {
            fontScale = scale
            setLocale(if (dark) Locale.SIMPLIFIED_CHINESE else Locale.US)
        })
        return ContextThemeWrapper(base, if (dark) R.style.AppThemeDark else R.style.AppThemeLight)
    }

    @Test fun materialBackgroundAndHeaderRenderExactlyOneHandle() {
        for (dark in listOf(false, true)) {
            val ctx = theme(dark)
            val legacy = AppBottomSheetDialog(ctx)
            legacy.setContentView(View(ctx).apply { minimumHeight = 200 })
            legacy.show()
            val id = com.google.android.material.R.id.design_bottom_sheet
            fun draw(dialog: AppBottomSheetDialog): Bitmap {
                val frame = checkNotNull(dialog.findViewById<FrameLayout>(id))
                frame.place(390)
                val image = Bitmap.createBitmap(390, frame.height, Bitmap.Config.ARGB_8888)
                frame.draw(Canvas(image))
                return image
            }
            // Verify the real drawable-v23 background is loaded on the original file menu.
            val old = draw(legacy)
            val surface = ctx.resolveThemedColor(R.attr.dashCard)
            assertEquals(surface, old.getPixel(150, 12))
            assertNotEquals(surface, old.getPixel(212, 12))
            old.recycle()
            legacy.dismiss()
            val choices = listOf(DashboardProfileChoice(java.util.UUID(0, 1), "Sample", "Local", true))
            val cases = listOf(
                DashboardSheet(ctx, "Example", {}, headerGapDp = 4).apply {
                    val rows = android.view.LayoutInflater.from(ctx).inflate(R.layout.dialog_profiles_menu, this, false)
                    addView(NestedScrollView(ctx).apply { addView(rows) }, -1, -2)
                },
                ProfileOrderSheet(ctx, emptyList(), {}) {},
                ProfileQuickSheet(ctx, profile, {}, {}, {}, {}),
                GroupQuickSheet(ctx, listOf(group.name), group.name, false, {}, {}) { _, _ -> },
                ProfileSwitcherSheet(ctx, choices, {}) {},
            )
            for (content in cases) {
                val dialog = AppBottomSheetDialog(ctx, startExpanded = content is ProfileSwitcherSheet)
                dialog.setDashboardContent(content)
                dialog.show()
                val image = draw(dialog)
                val handle = ctx.resolveThemedColor(R.attr.dashTextSecondary)
                assertEquals(10, content.getChildAt(0).top)
                assertEquals(28, content.getChildAt(0).width)
                assertEquals(4, content.getChildAt(0).height)
                assertEquals(handle, image.getPixel(195, 12))
                for (y in 5..19) for (x in 150..240) {
                    if (x !in 181..208 || y !in 10..13) {
                        assertEquals("extra line at $x/$y", surface, image.getPixel(x, y))
                    }
                }
                val close = content.button(R.string.close)
                assertTrue(close.width >= 48 && close.height >= 48)
                assertEquals(390 - 16, close.right + (close.parent as View).left)
                image.recycle()
                dialog.dismiss()
            }
        }
    }

    @Test fun profileMenuHasCompactRowsAndGrowsForLongText() {
        for ((width, scale) in listOf(390 to 1f, 320 to 2f, 720 to 1f)) {
            val ctx = theme(width != 720, scale)
            val menu = android.view.LayoutInflater.from(ctx).inflate(R.layout.dialog_profiles_menu, null) as ViewGroup
            if (width == 320) menu.layoutDirection = View.LAYOUT_DIRECTION_RTL
            val actions = (0 until menu.childCount).map { menu.getChildAt(it) as TextView }
            assertEquals(5, actions.size)
            val clicks = mutableListOf<Int>()
            actions.forEachIndexed { index, action ->
                action.setOnClickListener { clicks += index }
            }
            if (scale > 1) actions[3].text = "Share this profile with a QR code"
            menu.place(width - 32, 2000)
            for (row in actions) {
                assertTrue(row.height >= 54)
                if (scale == 1f) assertTrue(row.height <= 56)
                assertEquals(24, row.compoundDrawablesRelative[0].intrinsicWidth)
                assertTrue(row.isFocusable)
                assertTrue(row.height >= row.layout.height + row.paddingTop + row.paddingBottom)
                row.performClick()
            }
            if (scale > 1) assertTrue(actions[3].height > 56 && actions[3].lineCount > 1)
            assertEquals(listOf(0, 1, 2, 3, 4), clicks)
            actions[0].visibility = View.GONE
            actions[3].visibility = View.GONE
            menu.place(width - 32, 2000)
            assertEquals(actions.filter { it.visibility == View.VISIBLE }.sumOf { it.height }, menu.height)
        }
    }

    @Test fun profileActionsAndUnknownFields() {
        val ctx = theme()
        val clicks = mutableListOf<String>()
        val sheet = ProfileQuickSheet(ctx, profile, { clicks += "close" }, { clicks += "update" },
            { clicks += "details" }, { clicks += "all" })
        sheet.place()
        assertTrue(sheet.views().any { it is UsageBarView && it.usageProgress == 84 })
        sheet.button(R.string.dash_refresh_profile).performClick()
        sheet.button(R.string.sheet_details).performClick()
        sheet.views().first { it is TextView && it.text == ctx.getString(R.string.sheet_open_profiles) }.performClick()
        sheet.button(R.string.close).performClick()
        assertEquals(listOf("update", "details", "all", "close"), clicks)
        val file = ProfileQuickSheet(ctx, profile.copy(usage = null, expiry = null, progress = null,
            canUpdate = false, groups = null, proxies = null, rules = null, providers = null), {}, {}, {}, {})
        file.place()
        assertFalse(file.views().any { it is UsageBarView ||
            it.contentDescription == ctx.getString(R.string.dash_refresh_profile) })
        assertFalse(file.views().filterIsInstance<TextView>().any {
            it.text == ctx.getString(R.string.sheet_profile_counts) || it.text == ctx.getString(R.string.sheet_subscription)
        })
    }

    @Test fun searchLocateSelectTestAndRetryAreExplicit() {
        val actions = mutableListOf<GroupAction>()
        val sheet = GroupQuickSheet(theme(), listOf(group.name), group.name, false, {}, {}) { _, action ->
            actions += action
        }
        sheet.start()
        sheet.complete(group.name, group)
        sheet.place()
        val input = sheet.views().filterIsInstance<EditText>().single()
        val list = sheet.views().filterIsInstance<RecyclerView>().single()
        input.setText("  ZONE 27 ")
        sheet.place()
        assertEquals(1, list.adapter!!.itemCount)
        list.getChildAt(0).performClick()
        list.getChildAt(0).performClick()
        assertEquals(listOf(GroupAction.Load, GroupAction.Select("Zone 27")), actions)
        sheet.complete("other", group.copy(name = "other"))
        sheet.complete(group.name, group.copy(current = "Zone 27"))
        sheet.button(R.string.sheet_locate).performClick()
        sheet.place()
        assertEquals("", input.text.toString())
        assertEquals(28, list.adapter!!.itemCount)
        val selected = list.findViewHolderForAdapterPosition(27)!!.itemView as ProxyView
        assertTrue(selected.state!!.selected)
        selected.performClick()
        assertEquals(2, actions.size)
        selected.onDelayClick!!.invoke()
        assertEquals(GroupAction.Test("Zone 27"), actions.last())
        sheet.complete(group.name, group)
        sheet.button(R.string.delay_test).performClick()
        assertEquals(GroupAction.Test(), actions.last())
        sheet.complete(group.name, null)
        sheet.place()
        assertEquals(0, list.adapter!!.itemCount)
        sheet.views().first { it is TextView && it.text == sheet.context.getString(R.string.sheet_load_failed) }
            .performClick()
        assertEquals(GroupAction.Load, actions.last())
        assertEquals(5, actions.size)
    }

    @Test fun oneTestOrSelectionOnlyChangesAffectedRowsAndKeepsSearchReadOnlyWhenRequired() {
        val actions = mutableListOf<GroupAction>()
        val sheet = GroupQuickSheet(theme(), listOf(group.name), group.name, false, {}, {}) { _, action ->
            actions += action
        }
        sheet.start()
        sheet.complete(group.name, group)
        sheet.place()
        val input = sheet.views().filterIsInstance<EditText>().single()
        val list = sheet.views().filterIsInstance<RecyclerView>().single()
        val changed = mutableListOf<Int>()
        var reloads = 0
        list.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { reloads++ }
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                changed += (positionStart until positionStart + itemCount)
            }
        })
        fun node(index: Int) = list.findViewHolderForAdapterPosition(index)!!.itemView as ProxyView

        node(2).performClick()
        val selected = group.copy(current = "Zone 2", nodes = group.nodes.map { it.copy() })
        sheet.complete(group.name, selected)
        sheet.place()
        assertEquals(listOf(1, 2), changed)
        assertFalse(node(1).state!!.selected)
        assertTrue(node(2).state!!.selected)
        changed.clear()

        node(3).performLongClick()
        sheet.place()
        assertEquals(listOf(3), changed)
        assertTrue(node(3).state!!.testing)
        assertFalse(node(2).state!!.testing)
        changed.clear()
        sheet.complete(group.name, selected)
        sheet.place()
        assertEquals(listOf(3), changed)
        assertFalse(node(3).state!!.testing)
        changed.clear()
        sheet.complete(group.name, selected)
        assertTrue(changed.isEmpty())
        assertEquals(0, reloads)

        node(2).onDelayClick!!.invoke()
        input.setText("Zone 2")
        sheet.place()
        assertTrue(node(0).state!!.testing)
        val updated = selected.copy(selectable = false, nodes = selected.nodes.mapIndexed { i, proxy ->
            if (i == 2) proxy.copy(delay = 65535) else proxy
        })
        sheet.complete(group.name, updated)
        sheet.place()
        assertTrue(node(0).state!!.failed)
        assertFalse(node(0).state!!.testing)
        assertFalse(node(1).isClickable)
        assertTrue(node(1).isLongClickable)
        assertEquals(GroupAction.Test("Zone 2"), actions.last())
    }

    @Test fun reorderedResultsRebindClicksAndGroupTestReachesEveryRow() {
        val actions = mutableListOf<GroupAction>()
        val sheet = GroupQuickSheet(theme(), listOf(group.name), group.name, false, {}, {}) { _, action ->
            actions += action
        }
        sheet.start()
        sheet.complete(group.name, group)
        sheet.place()
        val list = sheet.views().filterIsInstance<RecyclerView>().single()
        sheet.button(R.string.delay_test).performClick()
        sheet.place()
        assertTrue((0 until list.childCount).all { (list.getChildAt(it) as ProxyView).state!!.testing })
        sheet.complete(group.name, group.copy(nodes = group.nodes.reversed()))
        sheet.place()
        val first = list.getChildAt(0) as ProxyView
        assertFalse(first.state!!.testing)
        assertEquals("Zone 27", first.state!!.title)
        first.performClick()
        assertEquals(GroupAction.Select("Zone 27"), actions.last())
    }

    @Test fun offlineAndAutomaticGroupsCannotChangeSelection() {
        for (offline in listOf(false, true)) {
            val actions = mutableListOf<GroupAction>()
            val sheet = GroupQuickSheet(theme(), listOf(group.name), group.name, offline, {}, {}) { _, action ->
                actions += action
            }
            sheet.start()
            sheet.complete(group.name, group.copy(current = "", selectable = offline))
            sheet.place()
            val card = sheet.views().filterIsInstance<ProxyView>().first()
            assertFalse(card.isClickable)
            assertFalse(card.state!!.selected)
            if (offline) {
                assertNull(card.onDelayClick)
                assertFalse(card.isLongClickable)
                assertFalse(sheet.views().any { it.contentDescription == sheet.context.getString(R.string.delay_test) })
            }
            assertEquals(listOf(GroupAction.Load), actions)
        }
    }

    @Test fun changingGroupClearsOnlySheetSearchAndDiscardsStaleResults() {
        val ctx = theme()
        val calls = mutableListOf<String>()
        val sheet = GroupQuickSheet(ctx, listOf(group.name, "Other"), group.name, false, {}, {}) { name, action ->
            assertEquals(GroupAction.Load, action)
            calls += name
        }
        activity.setContentView(sheet)
        sheet.start()
        sheet.complete(group.name, group)
        sheet.place()
        val input = sheet.views().filterIsInstance<EditText>().single()
        input.setText("Zone 1")
        sheet.views().first { it.contentDescription?.startsWith(ctx.getString(R.string.sheet_group)) == true }
            .performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val picker = ShadowApplication.getInstance().latestPopupWindow
        val choices = picker.contentView as RecyclerView
        assertTrue(choices.getChildAt(0).isSelected)
        choices.getChildAt(1).performClick()
        assertFalse(picker.isShowing)
        assertEquals(listOf(group.name, "Other"), calls)
        assertEquals("", input.text.toString())
        sheet.complete("Other", group.copy(name = "Other", nodes = group.nodes.take(2)))
        sheet.complete(group.name, group)
        sheet.place()
        assertEquals(2, sheet.views().filterIsInstance<RecyclerView>().single().adapter!!.itemCount)
        assertEquals(28, group.nodes.size)
    }

    @Test @Config(qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
    fun shortcutPickerTracksCurrentGroupAndReleasesDismissedRows() {
        activity.setTheme(R.style.AppThemeLight)
        val names = MutableList(31) { "Group $it" }
        val calls = mutableListOf<String>()
        val dialog = AppBottomSheetDialog(activity, startExpanded = false)
        val sheet = GroupQuickSheet(activity, names, names[15], false, dialog::dismiss, {}) { name, action ->
            assertEquals(GroupAction.Load, action)
            calls += name
        }
        dialog.setDashboardContent(sheet)
        dialog.show()
        sheet.start()
        sheet.complete(names[15], group.copy(name = names[15]))
        fun frames() = shadowOf(Looper.getMainLooper()).idleFor(440, java.util.concurrent.TimeUnit.MILLISECONDS)
        frames()
        val heading = sheet.views().filterIsInstance<TextView>().single {
            it.contentDescription?.startsWith(activity.getString(R.string.sheet_group)) == true
        }
        fun openMenu(): RecyclerView {
            assertTrue(heading.performClick())
            frames()
            val menu = ShadowApplication.getInstance().latestPopupWindow
            assertTrue(menu.isShowing)
            assertTrue(menu.height in 48..420)
            assertTrue(menu.width in 240..366)
            val xy = IntArray(2).also(heading::getLocationOnScreen)
            val list = menu.contentView as RecyclerView
            val pop = IntArray(2).also(list.rootView::getLocationOnScreen)
            assertTrue(kotlin.math.abs(pop[0] + menu.width / 2 - xy[0] - heading.width / 2) <= 1)
            val below = pop[1] >= xy[1] + heading.height
            val above = pop[1] + menu.height <= xy[1]
            assertTrue("menu at ${pop[1]} / ${menu.height} over heading at ${xy[1]}", below || above)
            assertTrue(pop[1] + menu.height <= 840)
            assertTrue(list.childCount in 1..9)
            assertEquals(31, list.adapter!!.itemCount)
            return list
        }
        fun RecyclerView.row(n: Int) = findViewHolderForAdapterPosition(n)!!.itemView as TextView
        val first = openMenu()
        assertTrue(first.row(15).isSelected)
        assertNotNull(first.row(15).compoundDrawablesRelative[2])
        val stale = first.row(16)
        first.row(15).performClick()
        frames()
        val next = openMenu()
        stale.performClick()
        next.scrollToPosition(30)
        frames()
        next.row(30).performClick()
        frames()
        assertEquals(listOf(names[15], names[30]), calls)
        assertFalse(heading.isEnabled)
        sheet.complete(names[30], group.copy(name = names[30]))
        val last = openMenu()
        assertTrue(last.row(30).isSelected)
        val waiting = last.row(29)
        dialog.dismiss()
        frames()
        assertFalse(ShadowApplication.getInstance().latestPopupWindow.isShowing)
        waiting.performClick()
        assertEquals(2, calls.size)
    }

    @Test fun constrainedWindowUsesSameGroupRowsInAResizableSheet() {
        activity.setTheme(R.style.AppThemeLight)
        val content = FrameLayout(activity)
        val anchor = object : TextView(activity) {
            override fun getWindowVisibleDisplayFrame(outRect: android.graphics.Rect) {
                val xy = IntArray(2).also(::getLocationOnScreen)
                outRect.set(0, xy[1] - 24, 320, xy[1] + height + 24)
            }
        }
        content.addView(anchor, FrameLayout.LayoutParams(180, 48))
        activity.setContentView(content)
        val calls = mutableListOf<String>()
        val picker = ProxyGroupPicker(anchor, content, listOf("Initial", "Next"), { "Initial" }) { calls += it }
        fun frames() = shadowOf(Looper.getMainLooper()).idleFor(440, java.util.concurrent.TimeUnit.MILLISECONDS)
        frames()
        assertTrue(anchor.performClick())
        frames()
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as AppBottomSheetDialog
        assertTrue(dialog.isShowing)
        val list = dialog.window!!.decorView.views().filterIsInstance<RecyclerView>().single()
        assertTrue(list.findViewHolderForAdapterPosition(0)!!.itemView.isSelected)
        list.findViewHolderForAdapterPosition(1)!!.itemView.performClick()
        frames()
        assertEquals(listOf("Next"), calls)
        assertFalse(dialog.isShowing)
        assertFalse(picker.dismiss())
    }

    @Test @Config(qualifiers = "ar-rEG-ldrtl-w320dp-h660dp-mdpi")
    fun offlinePickerKeepsLongNamesCheckedAndDoesNotSelectANode() {
        val ctx = theme(dark = true, scale = 2f)
        activity.window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        val names = MutableList(31) { "Group $it" }.apply { set(17, "🗂 " + "共享工作区 ".repeat(10)) }
        val calls = mutableListOf<String>()
        val sheet = GroupQuickSheet(ctx, names, names[17], true, {}, {}) { name, action ->
            assertEquals(GroupAction.Load, action)
            calls += name
        }
        activity.setContentView(sheet)
        sheet.start()
        sheet.complete(names[17], group.copy(name = names[17]))
        sheet.place(320, 650)
        val heading = sheet.views().first { it.contentDescription?.startsWith(ctx.getString(R.string.sheet_group)) == true }
        heading.performClick()
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        val popup = ShadowApplication.getInstance().latestPopupWindow
        val list = popup.contentView as RecyclerView
        assertTrue(popup.width <= 296 && popup.height <= 330)
        assertEquals(View.LAYOUT_DIRECTION_RTL, list.layoutDirection)
        val current = list.findViewHolderForAdapterPosition(17)!!.itemView as TextView
        assertTrue(current.isSelected && current.layout.getEllipsisCount(0) > 0)
        assertTrue(current.height >= maxOf(48, current.lineHeight))
        assertEquals(names[17], current.text)
        val changed = list.findViewHolderForAdapterPosition(18)!!.itemView
        names[18] = "Different"
        changed.performClick()
        assertEquals(listOf(names[17]), calls)
        assertFalse(popup.isShowing)
    }

    @Test fun materialPeekFitsContentExpandsAndReturnsWithFooterInView() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        for ((width, scale) in listOf(320 to 2f, 390 to 1f, 720 to 1f)) {
            val ctx = theme(width != 720, scale)
            val short = profile.copy(usage = null, expiry = null, groups = null, proxies = null,
                rules = null, providers = null, updated = null)
            val groups = GroupQuickSheet(ctx, listOf(group.name), group.name, false, {}, {}) { _, _ -> }
            groups.start()
            groups.complete(group.name, group)
            for (content in listOf(ProfileQuickSheet(ctx, profile, {}, {}, {}, {}),
                ProfileQuickSheet(ctx, short, {}, {}, {}, {}), groups)) {
                val behavior = BottomSheetBehavior<FrameLayout>().apply { isHideable = true }
                val frame = FrameLayout(ctx).apply {
                    setPadding(0, 0, 0, 22)
                    addView(DashboardPeekHost(content, behavior), -1, -2)
                }
                val root = CoordinatorLayout(ctx).apply {
                    addView(frame, CoordinatorLayout.LayoutParams(-1, -2).apply { this.behavior = behavior })
                }
                val window = FrameLayout(ctx).apply { addView(root, width, 800) }
                activity.setContentView(window)
                fun settle() {
                    repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(16, java.util.concurrent.TimeUnit.MILLISECONDS) }
                }
                fun footerVisible() {
                    val field = content.views().filterIsInstance<EditText>().singleOrNull() ?: return
                    val footer = field.parent as View
                    assertTrue(footer.bottom <= content.height)
                    assertTrue(field.height >= 48 && field.width >= 100)
                    val list = content.views().filterIsInstance<RecyclerView>().single()
                    assertTrue(list.height > 0 && list.bottom <= footer.top)
                }
                fun swipeHandle(distance: Int) {
                    val start = android.os.SystemClock.uptimeMillis()
                    val y = frame.top + 12f
                    fun event(action: Int, delta: Float) {
                        val motion = android.view.MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(),
                            action, width / 2f, y + delta, 0)
                        root.dispatchTouchEvent(motion)
                        motion.recycle()
                        shadowOf(Looper.getMainLooper()).idleFor(16, java.util.concurrent.TimeUnit.MILLISECONDS)
                    }
                    event(android.view.MotionEvent.ACTION_DOWN, 0f)
                    for (i in 1..16) event(android.view.MotionEvent.ACTION_MOVE, distance * i / 16f)
                    event(android.view.MotionEvent.ACTION_UP, distance.toFloat())
                    settle()
                }
                settle()
                assertEquals(10, content.getChildAt(0).top)
                val start = frame.top
                val expected = minOf(frame.height, ((800 - 22) * 0.53f).toInt() + 22)
                val hint = "width=$width height=${frame.height} top=$start visible=${content.height} expected=$expected"
                assertEquals(hint, BottomSheetBehavior.STATE_COLLAPSED, behavior.state)
                assertTrue(hint, kotlin.math.abs(800 - start - expected) <= 1)
                assertEquals(hint, 800 - start - 22, content.height)
                footerVisible()
                if (content is ProfileQuickSheet) {
                    val body = content.views().filterIsInstance<NestedScrollView>().single()
                    val all = body.views().filterIsInstance<TextView>().single { it.text == ctx.getString(R.string.sheet_open_profiles) }
                    body.scrollTo(0, body.getChildAt(0).height)
                    assertTrue(all.bottom <= body.height + body.scrollY)
                    body.scrollTo(0, 0)
                }
                if (width == 390 && frame.height > behavior.peekHeight) swipeHandle(-290)
                else {
                    behavior.state = BottomSheetBehavior.STATE_EXPANDED
                    settle()
                }
                assertEquals(800 - frame.height, frame.top)
                assertEquals(frame.height - 22, content.height)
                footerVisible()
                behavior.state = BottomSheetBehavior.STATE_COLLAPSED
                settle()
                assertEquals(start, frame.top)
                if (content === groups) {
                    root.layoutParams = FrameLayout.LayoutParams(width, 430)
                    settle()
                    footerVisible()
                    assertEquals(430 - frame.top - 22, content.height)
                    content.views().filterIsInstance<EditText>().single().setText("Zone 27")
                    settle()
                    footerVisible()
                    assertEquals(frame.height, 430 - frame.top)
                }
                if (width == 390 && content is ProfileQuickSheet) swipeHandle(370)
                else {
                    behavior.state = BottomSheetBehavior.STATE_HIDDEN
                    settle()
                }
                assertEquals(root.height, frame.top)
            }
        }
    }

    @Test fun sheetsKeepSearchActionsAndNodesWithinBounds() {
        for ((width, scale) in listOf(320 to 2f, 360 to 1f, 412 to 1.3f, 720 to 1f)) {
            for (dark in listOf(false, true)) for (rtl in listOf(false, true)) {
                val ctx = theme(dark, scale)
                val name = if (width == 360) "Example" else "Example ".repeat(16)
                val info = ProfileQuickSheet(ctx, profile.copy(name = name), {}, {}, {}, {})
                val proxies = GroupQuickSheet(ctx, listOf(name, "Other"), name, false, {}, {}) { _, _ -> }
                proxies.start()
                proxies.complete(name, group.copy(name = name))
                for (sheet in listOf(info, proxies)) {
                    sheet.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    sheet.place(width)
                    assertTrue(sheet.height in 240..830)
                    assertEquals(width, sheet.width)
                    assertEquals(48, sheet.button(R.string.close).width)
                    val strip = sheet.getChildAt(1) as ViewGroup
                    val close = sheet.button(R.string.close)
                    assertEquals(strip.width, close.right)
                    assertEquals(16, width - strip.left - close.right)
                    val title = strip.getChildAt(1) as TextView
                    assertEquals(1, title.maxLines)
                    assertEquals(width, 2 * strip.left + title.left + title.right)
                    assertEquals(10, sheet.getChildAt(0).top)
                    for (child in strip.views().filterIsInstance<android.widget.ImageButton>()) {
                        assertEquals(48, child.width)
                        assertEquals(48, child.height)
                        assertEquals(22, child.width - child.paddingLeft - child.paddingRight)
                        if (child !== close) assertTrue(child.right <= title.left)
                        else assertTrue(child.left >= title.right)
                    }
                    val bitmap = Bitmap.createBitmap(width, sheet.height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(ctx.resolveThemedColor(R.attr.dashCard))
                    sheet.draw(Canvas(bitmap))
                    bitmap.recycle()
                }
                val input = proxies.views().filterIsInstance<EditText>().single()
                assertTrue(input.width >= 100 && input.height >= 48)
                assertTrue((input.parent as View).bottom <= proxies.height)
                assertTrue(proxies.views().filterIsInstance<ProxyView>().isNotEmpty())
            }
        }
    }
}
