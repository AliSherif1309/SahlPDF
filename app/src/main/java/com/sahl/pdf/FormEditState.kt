package com.sahl.pdf

/** Pending or committed value for an AcroForm field. */
data class FormFieldEdit(
    val textValue: String? = null,
    val checked: Boolean? = null,
)

/**
 * Optimistic in-memory state machine for AcroForm edits with coalesced batch flushing.
 * Keeps UI state immediately responsive while debouncing and serializing disk writes.
 */
class FormEditState {

    data class FlushBatch(
        val edits: Map<String, FormFieldEdit>,
        val versions: Map<String, Long>,
        val dirtyPages: Set<Int>,
        val fieldsByPage: Map<Int, Set<String>>,
    )

    private data class VersionedEdit(
        val edit: FormFieldEdit,
        val version: Long,
    )

    var fields: List<FormField> = emptyList()
        private set

    private val baseline = HashMap<String, FormFieldEdit>()
    private val pending = LinkedHashMap<String, VersionedEdit>()
    private var inFlight: FlushBatch? = null
    private var nextVersion = 0L

    val isFlushInFlight: Boolean
        get() = inFlight != null

    fun hasPendingEdits(): Boolean = pending.isNotEmpty()

    fun hasPendingOrInFlight(): Boolean = pending.isNotEmpty() || inFlight != null

    private fun editFor(field: FormField): FormFieldEdit =
        if (field.kind == "checkbox") FormFieldEdit(checked = field.checked)
        else FormFieldEdit(textValue = field.value)

    private fun applyEdit(field: FormField, edit: FormFieldEdit): FormField =
        when (field.kind) {
            "checkbox" -> if (edit.checked != null) field.copy(checked = edit.checked) else field
            else -> if (edit.textValue != null) field.copy(value = edit.textValue) else field
        }

    /**
     * Replaces the disk baseline from [loaded] while preserving any pending/in-flight user edits
     * on top. Drops non-in-flight pending entries that already match the disk baseline.
     */
    fun loadFromDisk(loaded: List<FormField>) {
        baseline.clear()
        for (ff in loaded) {
            baseline[ff.fieldName] = editFor(ff)
        }
        val inFlightKeys = inFlight?.edits?.keys ?: emptySet()
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val (name, v) = it.next()
            if (name !in inFlightKeys && baseline[name] == v.edit) {
                it.remove()
            }
        }
        fields = loaded.map { ff ->
            val p = pending[ff.fieldName]?.edit
            if (p != null) applyEdit(ff, p) else ff
        }
    }

    /**
     * Applies [edit] optimistically to all widgets sharing [fieldName].
     * Cancels out non-in-flight pending edits that revert to the disk baseline.
     */
    fun recordEdit(fieldName: String, edit: FormFieldEdit): Boolean {
        val current = fields.firstOrNull { it.fieldName == fieldName } ?: return false
        if (editFor(current) == edit) return false
        fields = fields.map { ff ->
            if (ff.fieldName == fieldName) applyEdit(ff, edit) else ff
        }

        val inFlightKeys = inFlight?.edits?.keys ?: emptySet()
        if (baseline[fieldName] == edit && fieldName !in inFlightKeys) {
            pending.remove(fieldName)
        } else {
            pending[fieldName] = VersionedEdit(edit, ++nextVersion)
        }
        return true
    }

    /**
     * Flips the checked state of checkbox [fieldName] optimistically and returns the new state,
     * or null if no matching checkbox field exists.
     */
    fun toggleCheckbox(fieldName: String): Boolean? {
        val current = fields.firstOrNull { it.fieldName == fieldName && it.kind == "checkbox" } ?: return null
        val next = !current.checked
        return if (recordEdit(fieldName, FormFieldEdit(checked = next))) next else null
    }

    /** Returns field names whose current optimistic value differs from the disk baseline. */
    fun overriddenFieldNames(): Set<String> {
        if (fields.isEmpty()) return emptySet()
        val out = HashSet<String>()
        for (ff in fields) {
            val base = baseline[ff.fieldName]
            if (base == null || base != editFor(ff)) {
                out.add(ff.fieldName)
            }
        }
        return out
    }

    /**
     * Snapshots current pending edits into an immutable [FlushBatch] if no flush is in flight
     * and there are pending edits.
     */
    fun beginFlush(): FlushBatch? {
        if (inFlight != null || pending.isEmpty()) return null
        val edits = LinkedHashMap<String, FormFieldEdit>(pending.size)
        val versions = HashMap<String, Long>(pending.size)
        for ((k, v) in pending) {
            edits[k] = v.edit
            versions[k] = v.version
        }
        val dirtyPages = HashSet<Int>()
        val fieldsByPage = HashMap<Int, MutableSet<String>>()
        for (ff in fields) {
            if (ff.fieldName in edits) {
                dirtyPages.add(ff.page)
                fieldsByPage.getOrPut(ff.page) { HashSet() }.add(ff.fieldName)
            }
        }
        val batch = FlushBatch(edits, versions, dirtyPages, fieldsByPage)
        inFlight = batch
        return batch
    }

    /**
     * Marks [batch] as persisted to disk. Advances baseline for flushed fields and clears
     * pending entries unless a newer differing edit occurred while flushing.
     */
    fun completeFlushSuccess(batch: FlushBatch) {
        if (inFlight === batch) inFlight = null
        for ((k, edit) in batch.edits) {
            baseline[k] = edit
            val cur = pending[k]
            if (cur != null && (cur.version == batch.versions[k] || cur.edit == edit)) {
                pending.remove(k)
            }
        }
    }

    /**
     * Marks [batch] as failed (or read-only). Leaves baseline unchanged and drops any
     * pending entries that reverted back to baseline while flushing.
     */
    fun completeFlushFailure(batch: FlushBatch) {
        if (inFlight === batch) inFlight = null
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val (k, v) = it.next()
            if (baseline[k] == v.edit) {
                it.remove()
            }
        }
    }
}
