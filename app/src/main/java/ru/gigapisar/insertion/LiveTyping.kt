package ru.gigapisar.insertion

import android.accessibilityservice.InputMethod
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.inputmethod.SurroundingText
import androidx.annotation.RequiresApi
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicReference

/** What to change in the field to get from one draft to the next; only the end of it is retyped. */
data class DraftEdit(
    val keep: Int,
    val delete: Int,
) {
    companion object {
        /** [oldSettled] and [newSettled] are how much of each draft is no longer grey. */
        fun between(
            old: String,
            oldSettled: Int,
            new: String,
            newSettled: Int,
        ): DraftEdit {
            var keep = old.commonPrefixWith(new).length
            // Letters that change colour are typed again.
            if (oldSettled != newSettled) keep = minOf(keep, oldSettled, newSettled)
            // Half of an emoji is not a place to cut.
            if (keep > 0 && old[keep - 1].isHighSurrogate()) keep--
            return DraftEdit(keep, old.length - keep)
        }
    }
}

/** Where [draft] stands in [text]: once, as whole words, long enough not to be someone's own word; or -1. */
internal fun draftAt(
    text: String,
    draft: String,
): Int {
    if (draft.length < 8) return -1
    val at = text.indexOf(draft)
    if (at < 0 || text.lastIndexOf(draft) != at) return -1
    val left = text.getOrNull(at - 1)
    val right = text.getOrNull(at + draft.length)
    return if (left?.isLetterOrDigit() == true || right?.isLetterOrDigit() == true) -1 else at
}

/**
 * The words of one take, typed into the field while the person speaks, over the channel the
 * keyboard uses (Android 13+). Words the model may still change are grey where the app keeps
 * colours. Before each change the draft must still be right before the cursor: once the person
 * types, moves the cursor or sends the message, nothing more is touched blindly.
 *
 * Everything that talks to the app runs on [worker]: an app that is slow to answer must not
 * hold up the main thread.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class LiveTyping(
    private val worker: ExecutorService,
    private val connection: () -> InputMethod.AccessibilityInputConnection?,
    /** Called once, on the worker, when the field cannot be typed into live (any more). */
    private val onLost: () -> Unit,
) {
    private class Draft(
        val settled: String,
        val tentative: String,
    )

    private val next = AtomicReference<Draft?>()

    // Worker thread only.
    private var started = false
    private var closed = false
    private var before: Char? = null
    private var typed = ""
    private var solid = 0
    private var misses = 0

    @Volatile
    var lost = false
        private set

    /** Shows the words heard so far; drafts the app has no time for are skipped. */
    fun show(
        settled: String,
        tentative: String,
    ) {
        if (lost || next.getAndSet(Draft(settled, tentative)) != null) return
        later {
            val draft = next.getAndSet(null) ?: return@execute
            if (closed || lost) return@execute
            val gap = if (draft.settled.isEmpty() || draft.tentative.isEmpty()) "" else " "
            if (!write(draft.settled + gap + draft.tentative, draft.settled.length)) missed()
        }
    }

    sealed interface End {
        /** Nothing was typed live: the text goes in the usual way. */
        data object Untouched : End

        /** The draft is now the final text. */
        data object Done : End

        /** The draft is somewhere in the field but not before the cursor, or was sent. */
        class Moved(
            val typed: String,
        ) : End
    }

    /** Turns the draft into [text]; empty takes it back. Blocking, not for the main thread. */
    fun finish(text: String): End =
        try {
            settle(text)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The service is stopping: the draft stays as it is, and nothing is typed anew.
            End.Moved("")
        }

    private fun settle(text: String): End =
        worker
            .submit(
                Callable {
                    closed = true
                    when {
                        typed.isEmpty() -> End.Untouched
                        !lost && write(text, text.length) -> End.Done
                        else -> End.Moved(typed.trimStart())
                    }
                },
            ).get()

    private fun later(work: () -> Unit) {
        try {
            worker.execute(work)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    /** The recording was thrown away: so is its draft. */
    fun withdraw() {
        later {
            if (!closed && !lost && typed.isNotEmpty()) write("", 0)
            closed = true
        }
    }

    /** A field may not answer right after it got the focus: before the first word it gets a few tries. */
    private fun missed() {
        if (typed.isEmpty() && ++misses < TRIES) return
        lost = true
        onLost()
    }

    private fun write(
        text: String,
        settled: Int,
    ): Boolean =
        try {
            val field = connection()
            if (field == null) {
                false
            } else if (!started && text.isEmpty()) {
                true
            } else if (!started && !begin(field)) {
                false
            } else {
                apply(field, text, settled)
            }
        } catch (_: Throwable) {
            false
        }

    private fun begin(field: InputMethod.AccessibilityInputConnection): Boolean {
        val around = field.getSurroundingText(1, 0, 0) ?: return false
        // Selected text would be gone for good if the take is cancelled.
        if (around.selectionStart != around.selectionEnd) return false
        before = around.text.take(around.selectionStart.coerceIn(0, around.text.length)).lastOrNull()
        started = true
        return true
    }

    /** A busy app may not answer once; that alone does not mean the draft is gone. */
    private fun surrounding(field: InputMethod.AccessibilityInputConnection): SurroundingText? {
        for (attempt in 1 until TRIES) {
            field.getSurroundingText(typed.length, 0, 0)?.let { return it }
            Thread.sleep(RETRY_MS)
        }
        return field.getSurroundingText(typed.length, 0, 0)
    }

    private fun apply(
        field: InputMethod.AccessibilityInputConnection,
        text: String,
        settled: Int,
    ): Boolean {
        val gap = Spacing.separator(before, text)
        val whole = gap + text
        val dark = gap.length + settled
        if (whole == typed && dark == solid) return true
        // Where the cursor is, counted from the start of the field; -1 when the app does not say.
        var cursor = -1
        if (typed.isNotEmpty()) {
            val around = surrounding(field) ?: return false
            if (around.selectionStart != around.selectionEnd) return false
            if (around.text.take(around.selectionStart.coerceIn(0, around.text.length)).toString() != typed) return false
            if (around.offset >= 0) cursor = around.offset + around.selectionStart
        }
        val edit = DraftEdit.between(typed, solid, whole, dark)
        val tail = SpannableString(whole.substring(edit.keep))
        val greyFrom = (dark - edit.keep).coerceAtLeast(0)
        if (greyFrom < tail.length) {
            tail.setSpan(ForegroundColorSpan(GREY), greyFrom, tail.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (edit.delete > 0) {
            // The keyboard may be composing the last word, and that word would be replaced in
            // place of ours: an empty commit ends the composing first.
            field.commitText("", 1, null)
            if (tail.isNotEmpty() && cursor >= edit.delete) {
                // Typed over in one step. Deleted first, the field gets shorter for a moment, and a
                // messenger moves its buttons to and fro (the paper clip in Telegram).
                field.setSelection(cursor - edit.delete, cursor)
            } else {
                field.deleteSurroundingText(edit.delete, 0)
            }
        }
        if (tail.isNotEmpty()) field.commitText(tail, 1, null)
        typed = whole
        solid = dark
        // All the words were taken back: the next ones look at the field anew.
        if (typed.isEmpty()) started = false
        return true
    }

    private companion object {
        const val TRIES = 5
        const val RETRY_MS = 60L

        /** Readable on both a white and a dark field. */
        const val GREY = 0xFF8A8D94.toInt()
    }
}
