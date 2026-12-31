package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.github.kr328.clash.design.ui.Surface
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.design.util.setOnSurfaceInsetsListener
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

abstract class Design<R>(val context: Context) :
    CoroutineScope by CoroutineScope(Dispatchers.Unconfined) {
    abstract val root: View

    val surface = Surface()
    val requests: Channel<R> = Channel(Channel.UNLIMITED)

    // Embedded pages show snackbars in the shell, not in the pager's own
    // CoordinatorLayout behind the fixed floating navigation overlay.
    private var toastHost: WeakReference<View>? = null
    private var toastAnchor: WeakReference<View>? = null

    internal fun setToastHost(host: View, anchor: View) {
        toastHost = WeakReference(host)
        toastAnchor = WeakReference(anchor)
    }

    suspend fun showToast(
        resId: Int,
        duration: ToastDuration,
        configure: Snackbar.() -> Unit = {}
    ) {
        return showToast(context.getString(resId), duration, configure)
    }

    suspend fun showToast(
        message: CharSequence,
        duration: ToastDuration,
        configure: Snackbar.() -> Unit = {}
    ) {
        withContext(Dispatchers.Main.immediate) {
            val host = toastHost?.get()?.takeIf { it.isAttachedToWindow }
            val anchor = toastAnchor?.get()?.takeIf { it.isAttachedToWindow }
            val embedded = host != null && anchor != null
            Snackbar.make(
                if (embedded) checkNotNull(host) else root,
                message,
                when (duration) {
                    ToastDuration.Short -> Snackbar.LENGTH_SHORT
                    ToastDuration.Long -> Snackbar.LENGTH_LONG
                    ToastDuration.Indefinite -> Snackbar.LENGTH_INDEFINITE
                }
            ).apply {
                if (embedded) {
                    setAnchorView(anchor)
                    setAnchorViewLayoutListenerEnabled(true)
                }
                configure()
            }.show()
        }
    }

    init {
        when (context) {
            is AppCompatActivity -> registerInsets(context.window.decorView, surface)
        }
    }

    companion object {
        // One decorView can host several designs at once (the shell's tab
        // pages). A plain setOnApplyWindowInsetsListener per design would
        // let each new design overwrite the previous one's listener, so
        // only the last-created design ever received window insets and the
        // other pages rendered under the status bar. Keep a registry of
        // surfaces per decorView and fan the insets out to all of them.
        private val surfacesByDecorView =
            Collections.synchronizedMap(
                WeakHashMap<View, MutableSet<WeakReference<Surface>>>()
            )

        private fun registerInsets(decorView: View, surface: Surface) {
            val surfaces = synchronized(surfacesByDecorView) {
                surfacesByDecorView.getOrPut(decorView) { mutableSetOf() }
            }
            val first = synchronized(surfaces) {
                val wasEmpty = surfaces.isEmpty()
                surfaces.add(WeakReference(surface))
                wasEmpty
            }

            if (first) {
                decorView.setOnSurfaceInsetsListener { insets, windowInsets ->
                    val targets = synchronized(surfaces) {
                        surfaces.removeAll { it.get() == null }
                        surfaces.mapNotNull { it.get() }
                    }
                    targets.forEach { target ->
                        // The IME can change while the system bars stay exactly the same.
                        target.onWindowInsets?.invoke(windowInsets)
                        if (target.insets != insets) {
                            target.insets = insets
                        }
                    }
                }
            } else {
                // Listener already installed; ask for a fresh dispatch so
                // the newly registered surface gets the current insets.
                decorView.requestApplyInsets()
            }
        }
    }
}