package com.fishaudio.agent.example

import android.graphics.Rect
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Keeps a screen's content [padding] away from the edges, and out from under
 * the status bar, the navigation bar and the keyboard. Android 15 and later
 * draw an app edge to edge, behind all three.
 */
internal fun View.keepClearOfSystemBars(padding: Int) {
    setPadding(padding, padding, padding, padding)
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val covered = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime(),
        )
        view.setPadding(
            padding + covered.left,
            padding + covered.top,
            padding + covered.right,
            padding + covered.bottom,
        )
        // The field that is being typed in comes up with the keyboard.
        if (insets.isVisible(WindowInsetsCompat.Type.ime())) {
            view.findFocus()?.let { typedIn ->
                typedIn.post { typedIn.requestRectangleOnScreen(Rect(0, 0, typedIn.width, typedIn.height)) }
            }
        }
        WindowInsetsCompat.CONSUMED
    }
}
