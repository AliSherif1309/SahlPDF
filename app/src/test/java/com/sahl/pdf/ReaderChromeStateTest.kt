package com.sahl.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChromeStateTest {

    @Test
    fun barsStartVisibleByDefault() {
        val state = ReaderChromeState()
        assertTrue(state.visible)
    }

    @Test
    fun barsRemainVisibleWhenDocumentOpens() {
        val state = ReaderChromeState()
        assertFalse(state.onDocumentOpened())
        assertTrue(state.visible)
    }

    @Test
    fun documentTapTogglesBarsVisibility() {
        val state = ReaderChromeState()
        assertTrue(state.onDocumentTap(searchOpen = false))
        assertFalse(state.visible)

        assertTrue(state.onDocumentTap(searchOpen = false))
        assertTrue(state.visible)
    }

    @Test
    fun documentTapDoesNotHideBarsWhileSearchIsOpen() {
        val state = ReaderChromeState()
        assertFalse(state.onDocumentTap(searchOpen = true))
        assertTrue(state.visible)
    }

    @Test
    fun setVisibleIsIdempotent() {
        val state = ReaderChromeState()
        assertFalse(state.setVisible(true))
        assertTrue(state.visible)

        assertTrue(state.setVisible(false))
        assertFalse(state.visible)

        assertFalse(state.setVisible(false))
        assertFalse(state.visible)
    }

    @Test
    fun chromeInsetsMatchVisibilityState() {
        val state = ReaderChromeState()
        assertEquals(120f to 96f, state.chromeInsets(120f, 96f))

        state.setVisible(false)
        assertEquals(0f to 0f, state.chromeInsets(120f, 96f))

        state.setVisible(true)
        assertEquals(120f to 96f, state.chromeInsets(120f, 96f))
    }
}
