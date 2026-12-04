package com.sahl.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FormEditStateTest {

    private fun cb(page: Int, name: String, checked: Boolean = false) =
        FormField(page, name, "checkbox", "", checked, NormRect(0.1f, 0.1f, 0.2f, 0.2f))

    private fun txt(page: Int, name: String, value: String = "") =
        FormField(page, name, "text", value, false, NormRect(0.3f, 0.1f, 0.6f, 0.2f))

    @Test
    fun toggleAndTextEdit_updateOptimisticallyAndTrackOverrides() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(0, "cb1", false), txt(1, "name", "Ali")))

        assertFalse(state.hasPendingEdits())
        assertEquals(emptySet<String>(), state.overriddenFieldNames())

        assertEquals(true, state.toggleCheckbox("cb1"))
        assertTrue(state.fields[0].checked)
        assertTrue(state.hasPendingEdits())
        assertEquals(setOf("cb1"), state.overriddenFieldNames())

        // No-op text edit returns false and does not create pending override
        assertFalse(state.recordEdit("name", FormFieldEdit(textValue = "Ali")))
        assertEquals(setOf("cb1"), state.overriddenFieldNames())

        // Actual text edit updates field and marks overridden
        assertTrue(state.recordEdit("name", FormFieldEdit(textValue = "Sahl")))
        assertEquals("Sahl", state.fields[1].value)
        assertEquals(setOf("cb1", "name"), state.overriddenFieldNames())

        // Unknown field returns null / false
        assertNull(state.toggleCheckbox("missing"))
        assertFalse(state.recordEdit("missing", FormFieldEdit(textValue = "x")))
    }

    @Test
    fun rapidDoubleToggle_cancelsOutBeforeFlush() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(2, "cb1", false)))

        assertEquals(true, state.toggleCheckbox("cb1"))
        assertTrue(state.hasPendingEdits())

        assertEquals(false, state.toggleCheckbox("cb1"))
        assertFalse(state.fields[0].checked)
        assertFalse(state.hasPendingEdits())
        assertFalse(state.hasPendingOrInFlight())
        assertEquals(emptySet<String>(), state.overriddenFieldNames())
        assertNull(state.beginFlush())
    }

    @Test
    fun coalescesMultipleEditsAcrossPagesIntoSingleFlushBatch() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(0, "a", false), cb(3, "b", true), txt(5, "c", "")))

        state.toggleCheckbox("a")
        state.toggleCheckbox("b")
        state.recordEdit("c", FormFieldEdit(textValue = "done"))

        val batch = state.beginFlush()
        assertNotNull(batch)
        batch!!
        assertEquals(3, batch.edits.size)
        assertEquals(FormFieldEdit(checked = true), batch.edits["a"])
        assertEquals(FormFieldEdit(checked = false), batch.edits["b"])
        assertEquals(FormFieldEdit(textValue = "done"), batch.edits["c"])
        assertEquals(setOf(0, 3, 5), batch.dirtyPages)
        assertEquals(setOf("a"), batch.fieldsByPage[0])
        assertEquals(setOf("b"), batch.fieldsByPage[3])
        assertEquals(setOf("c"), batch.fieldsByPage[5])
        assertTrue(state.isFlushInFlight)
        assertNull(state.beginFlush())

        state.completeFlushSuccess(batch)
        assertFalse(state.isFlushInFlight)
        assertFalse(state.hasPendingEdits())
        assertFalse(state.hasPendingOrInFlight())
        assertEquals(emptySet<String>(), state.overriddenFieldNames())
    }

    @Test
    fun editSameFieldWhileFlushInFlight_retainsNewerEditOrClearsMatchingRoundTrip() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(1, "cb1", false), cb(1, "cb2", false)))

        // Both start as false -> toggle both to true and begin flush
        state.toggleCheckbox("cb1")
        state.toggleCheckbox("cb2")
        val batch1 = state.beginFlush()!!

        // While flush1 (writing true) is in flight:
        // - cb1 is toggled back to false (must stay pending after flush1 commits true!)
        // - cb2 is toggled to false and back to true (matches flush1, should clear cleanly)
        assertEquals(false, state.toggleCheckbox("cb1"))
        assertEquals(false, state.toggleCheckbox("cb2"))
        assertEquals(true, state.toggleCheckbox("cb2"))

        state.completeFlushSuccess(batch1)
        assertFalse(state.isFlushInFlight)
        assertTrue(state.hasPendingEdits())
        assertEquals(setOf("cb1"), state.overriddenFieldNames())
        assertFalse(state.fields[0].checked)
        assertTrue(state.fields[1].checked)

        val batch2 = state.beginFlush()!!
        assertEquals(mapOf("cb1" to FormFieldEdit(checked = false)), batch2.edits)
        state.completeFlushSuccess(batch2)
        assertFalse(state.hasPendingOrInFlight())
        assertEquals(emptySet<String>(), state.overriddenFieldNames())
    }

    @Test
    fun editDifferentFieldWhileFlushInFlight_triggersFollowUpFlush() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(0, "a", false), cb(4, "b", false)))

        state.toggleCheckbox("a")
        val batch1 = state.beginFlush()!!

        state.toggleCheckbox("b")
        assertEquals(setOf("a", "b"), state.overriddenFieldNames())

        state.completeFlushSuccess(batch1)
        assertTrue(state.hasPendingEdits())
        assertEquals(setOf("b"), state.overriddenFieldNames())

        val batch2 = state.beginFlush()!!
        assertEquals(mapOf("b" to FormFieldEdit(checked = true)), batch2.edits)
        assertEquals(setOf(4), batch2.dirtyPages)
        state.completeFlushSuccess(batch2)
        assertFalse(state.hasPendingOrInFlight())
        assertEquals(emptySet<String>(), state.overriddenFieldNames())
    }

    @Test
    fun completeFlushFailure_preservesPendingEditsAndBaselineUnchanged() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(0, "a", false), cb(0, "b", false)))

        state.toggleCheckbox("a")
        state.toggleCheckbox("b")
        val batch = state.beginFlush()!!

        // Revert 'b' back to baseline (false) while flush is in flight
        state.toggleCheckbox("b")

        state.completeFlushFailure(batch)
        assertFalse(state.isFlushInFlight)
        assertTrue(state.hasPendingEdits())
        // 'a' remains pending & overridden; 'b' matches baseline so it is dropped
        assertEquals(setOf("a"), state.overriddenFieldNames())

        val retryBatch = state.beginFlush()!!
        assertEquals(mapOf("a" to FormFieldEdit(checked = true)), retryBatch.edits)
    }

    @Test
    fun multiWidgetField_updatesAllWidgetsAndCollectsAllDirtyPages() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(0, "shared", false), cb(2, "shared", false), cb(5, "other", false)))

        assertEquals(true, state.toggleCheckbox("shared"))
        assertTrue(state.fields[0].checked)
        assertTrue(state.fields[1].checked)
        assertFalse(state.fields[2].checked)

        val batch = state.beginFlush()!!
        assertEquals(setOf(0, 2), batch.dirtyPages)
        assertEquals(setOf("shared"), batch.fieldsByPage[0])
        assertEquals(setOf("shared"), batch.fieldsByPage[2])
        assertNull(batch.fieldsByPage[5])
    }

    @Test
    fun loadFromDisk_mergesBaselineWhilePreservingPendingEdits() {
        val state = FormEditState()
        state.loadFromDisk(listOf(cb(0, "a", false), cb(1, "b", false), txt(2, "t", "old")))

        state.toggleCheckbox("a")
        state.recordEdit("t", FormFieldEdit(textValue = "new"))

        // Disk reload arrives where 'a' is still false, 'b' became true on disk, 't' is still "old"
        state.loadFromDisk(listOf(cb(0, "a", false), cb(1, "b", true), txt(2, "t", "old")))
        assertTrue(state.fields[0].checked)
        assertTrue(state.fields[1].checked)
        assertEquals("new", state.fields[2].value)
        assertEquals(setOf("a", "t"), state.overriddenFieldNames())

        // If disk reload shows 'a' is already true, 'a' drops from pending & overridden
        state.loadFromDisk(listOf(cb(0, "a", true), cb(1, "b", true), txt(2, "t", "old")))
        assertEquals(setOf("t"), state.overriddenFieldNames())
        val batch = state.beginFlush()!!
        assertEquals(mapOf("t" to FormFieldEdit(textValue = "new")), batch.edits)
    }
}
