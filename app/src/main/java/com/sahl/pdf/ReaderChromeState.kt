package com.sahl.pdf

/**
 * Tracks visibility and inset behavior of the PDF viewer's top and bottom chrome bars.
 * Bars start visible on open and only toggle via explicit user actions (e.g. document tap).
 */
internal class ReaderChromeState(initialVisible: Boolean = true) {

    var visible: Boolean = initialVisible
        private set

    fun setVisible(show: Boolean): Boolean {
        if (show == visible) return false
        visible = show
        return true
    }

    fun onDocumentTap(searchOpen: Boolean): Boolean {
        if (searchOpen) return false
        return setVisible(!visible)
    }

    fun onDocumentOpened(): Boolean = false

    fun chromeInsets(topBarHeightPx: Float, bottomBarHeightPx: Float): Pair<Float, Float> =
        if (visible) topBarHeightPx to bottomBarHeightPx else 0f to 0f
}
