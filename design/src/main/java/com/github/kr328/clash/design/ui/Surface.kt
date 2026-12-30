package com.github.kr328.clash.design.ui

import androidx.databinding.BaseObservable
import androidx.databinding.Bindable
import com.github.kr328.clash.design.BR

class Surface : BaseObservable() {
    /**
     * Height (px) of the shell's floating glass bottom nav overlaying
     * this page, 0 in standalone activities. Scrollable content adds it
     * to its bottom padding so the last item can scroll clear of the
     * nav while still passing underneath it (see-through glass).
     */
    var bottomOverlay: Int = 0
        @Bindable get
        set(value) {
            field = value

            notifyPropertyChanged(BR.bottomOverlay)
        }

    var insets: Insets = Insets.EMPTY
        @Bindable get
        set(value) {
            field = value

            notifyPropertyChanged(BR.insets)
        }
}