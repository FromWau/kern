package com.fromwau.kern.logger

/** The blocks given to [TaggedLogger.fields], the first call's first. */
internal class BoundFields(private val blocks: List<() -> Map<String, Any?>>) {
    operator fun plus(block: () -> Map<String, Any?>): BoundFields = BoundFields(blocks + block)

    /**
     * What each block returns for one entry, and then [own], a later value of a key replacing an earlier one. A block
     * that throws is told to [onThrow] and leaves a placeholder. For an entry one of the blocks logs, just [own]: were
     * they to run again for it, they would without end.
     */
    inline fun with(
        own: Map<String, Any?>,
        onThrow: (Throwable) -> Unit,
    ): Map<String, Any?> {
        if (isReadingFields) return own
        val all = mutableMapOf<String, Any?>()
        isReadingFields = true
        try {
            for (block in blocks) {
                try {
                    all.putAll(block())
                } catch (e: Throwable) {
                    onThrow(e)
                    all += fieldsThrew(e)
                }
            }
        } finally {
            isReadingFields = false
        }
        all.putAll(own)
        return all
    }
}

/** What stands in an entry for the fields that could not be read because of [thrown]. */
internal fun fieldsThrew(thrown: Throwable): Map<String, Any?> =
    mapOf("fields" to "<fields threw ${thrown::class.simpleName}>")
