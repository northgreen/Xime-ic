package com.kingzcheung.xime.keyboard.prediction

class ConfirmedCodeTracker {
    data class Context(val session: Long, val schema: String, val ascii: Boolean, val generation: Long)
    data class Sample(val context: Context, val code: String)

    private var activeContext: Context? = null
    private var tracked = ""
    private var clean = false

    @Synchronized
    fun onLetter(context: Context, before: String, after: String, letter: Char, trusted: Boolean, accepted: Boolean) {
        if (activeContext != context) invalidate()
        activeContext = context
        // Only a genuinely empty ledger/engine snapshot establishes a new token.
        if (before.isEmpty()) {
            tracked = ""
            clean = true
        }
        val previous = canonical(before, context.ascii)
        val next = canonical(after, context.ascii)
        val added = canonical(letter.toString(), context.ascii)
        if (!clean || !validSchema(context.schema) || !trusted || !accepted ||
            previous != tracked || next == null || added == null || added.length != 1 ||
            next != previous + added || next.isEmpty()
        ) {
            clean = false
            return
        }
        tracked = next
    }

    @Synchronized
    fun confirm(context: Context, before: String, fullyConsumed: Boolean, verified: Boolean): Sample? {
        val sample = if (activeContext == context && clean && tracked.isNotEmpty() &&
            tracked == canonical(before, context.ascii) && fullyConsumed && verified
        ) Sample(context, tracked) else null
        invalidate()
        return sample
    }

    @Synchronized
    fun invalidate() {
        activeContext = null
        tracked = ""
        clean = false
    }

    private fun canonical(input: String, ascii: Boolean): String? {
        val code = input.lowercase().let { lowered ->
            if (ascii) lowered else lowered.filterNot { it == '\'' || it == ' ' }
        }
        return code.takeIf { it.length <= 128 && it.all { letter -> letter in 'a'..'z' } }
    }

    private fun validSchema(schema: String): Boolean =
        schema.length in 1..128 && schema.isNotBlank() && schema.none { it.isISOControl() }
}
