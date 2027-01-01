package ru.gigapisar.insertion

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityNodeInfo
import ru.gigapisar.R

class TextInserter(
    private val context: Context,
) {
    private val mainHandler =
        Handler(Looper.getMainLooper())

    /**
     * Puts [text] on the clipboard. A [transient] clip is only there to be pasted: it is marked
     * sensitive, so Android shows no preview of it and keyboards keep it out of their history.
     */
    fun putToClipboard(
        text: String,
        transient: Boolean = false,
    ) {
        val clipboard =
            context.getSystemService(
                Context.CLIPBOARD_SERVICE,
            ) as ClipboardManager

        val clip = ClipData.newPlainText(context.getString(R.string.clipboard_label), text)
        if (transient) {
            clip.description.extras =
                PersistableBundle().apply {
                    putBoolean(
                        if (Build.VERSION.SDK_INT >=
                            Build.VERSION_CODES.TIRAMISU
                        ) {
                            ClipDescription.EXTRA_IS_SENSITIVE
                        } else {
                            "android.content.extra.IS_SENSITIVE"
                        },
                        true,
                    )
                }
        }
        clipboard.setPrimaryClip(clip)
    }

    /** Where a dictation went in: the field and the offset of the text, so it can be swapped back. */
    class Insertion(
        val node: AccessibilityNodeInfo,
        val start: Int,
        /** Typed over the keyboard channel: the field itself is not ours to read or write. */
        val keyboard: Boolean = false,
    )

    /**
     * Puts [text] into the focused field at the cursor. First written straight into the field,
     * without the clipboard: Android then shows no "pasted from clipboard" popup over the
     * keyboard and whatever the user copied stays in the clipboard. Fields that do not take
     * text that way (some rich editors, password fields) get the old paste through the clipboard.
     * Returns null when the text did not go in.
     */
    fun insertIntoFocusedField(
        fallbackNode: AccessibilityNodeInfo?,
        text: String,
        allowPaste: Boolean = true,
    ): Insertion? {
        val node = findFocusedNode() ?: fallbackNode ?: return null
        return try {
            if (!node.isEnabled) return null
            // Editors that draw their own text view (Samsung Notes) are not editable to us at
            // all; what they do have is the keyboard channel.
            if (!node.isEditable) return commitThroughKeyboard(node, text)
            // With paste as the fallback, wait only briefly; without it, a late field gets more time
            // before the user is offered to copy (Telegram on Honor shows the text after ~1 s).
            insertDirectly(node, text, if (allowPaste) VERIFY_SHORT_MS else VERIFY_LONG_MS)
                ?: (if (allowPaste) paste(node, text) else null)
                ?: commitThroughKeyboard(node, text)
        } catch (_: Throwable) {
            null
        }
    }

    /** How a take typed live ended; [insertion] is null when its text could not be put right. */
    class Live(
        val insertion: Insertion?,
    )

    /**
     * Makes the draft of [typing] the final [text]. Null when nothing was typed live and the text
     * is still to be inserted. Blocking, not for the main thread.
     */
    fun settleLive(
        typing: LiveTyping,
        fallbackNode: AccessibilityNodeInfo?,
        text: String,
    ): Live? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val end = typing.finish(text)
        if (end is LiveTyping.End.Untouched) return null
        val node = findFocusedNode() ?: fallbackNode ?: return Live(null)
        val plain = node.className?.toString() == "android.widget.EditText"
        if (end is LiveTyping.End.Moved) {
            // The person typed or moved the cursor meanwhile: one clear match is still ours to change.
            // Never inserted anew: the draft is in the field, or was already sent.
            val at = if (plain && node.refresh()) fieldText(node).indexOf(end.typed) else -1
            if (at < 0) return Live(null)
            val insertion = Insertion(node, at)
            val unique = fieldText(node).lastIndexOf(end.typed) == at
            return Live(insertion.takeIf { unique && replaceInserted(it, end.typed, text) })
        }
        if (plain && text.isNotEmpty()) {
            // The app may show the change a moment later.
            for (attempt in 0 until LIVE_CHECKS) {
                if (attempt > 0) Thread.sleep(VERIFY_FIRST_STEP_MS)
                if (!node.refresh()) break
                val start = node.textSelectionStart - text.length
                if (start >= 0 && fieldText(node).startsWith(text, start)) return Live(Insertion(node, start))
            }
        }
        return Live(Insertion(node, -1, keyboard = true))
    }

    /** The field's text now, to check it before an edit; null when it cannot be read. */
    fun currentText(insertion: Insertion): String? =
        try {
            if (insertion.keyboard || !insertion.node.refresh()) null else fieldText(insertion.node)
        } catch (_: Throwable) {
            null
        }

    /**
     * Swaps [inserted] at [insertion] back to [original]. False when the field changed since
     * (the user typed, or left the app): then nothing is touched blindly.
     */
    fun replaceInserted(
        insertion: Insertion,
        inserted: String,
        original: String,
    ): Boolean =
        try {
            if (insertion.keyboard) return replaceThroughKeyboard(inserted, original)
            val node = insertion.node
            if (!node.refresh()) return false
            val current = fieldText(node)
            val at =
                if (current.startsWith(inserted, insertion.start)) {
                    insertion.start
                } else {
                    // The app may have shifted the text a little (e.g. trimmed a space); accept one clear match.
                    current.indexOf(inserted).takeIf { it >= 0 && it == current.lastIndexOf(inserted) } ?: return false
                }
            setText(node, current.substring(0, at) + original + current.substring(at + inserted.length), at + original.length)
        } catch (_: Throwable) {
            false
        }

    /**
     * The channel the keyboard types through (Android 13+): open while some app's editor takes
     * input, whatever the app draws the editor with. Null on older Android and with no editor.
     */
    private fun keyboardConnection(): InputMethod.AccessibilityInputConnection? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                (context as? AccessibilityService)?.inputMethod?.currentInputConnection
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

    /** Types [text] at the cursor over the keyboard channel; the clipboard is not touched. */
    private fun commitThroughKeyboard(
        node: AccessibilityNodeInfo,
        text: String,
    ): Insertion? {
        val connection = keyboardConnection() ?: return null
        val before = connection.getSurroundingText(1, 0, 0)?.let { around ->
            around.text.take(around.selectionStart.coerceIn(0, around.text.length)).lastOrNull()
        }
        connection.commitText(Spacing.separator(before, text) + text, 1, null)
        return Insertion(node, -1, keyboard = true)
    }

    /** The text is still right before the cursor: it goes, and the original takes its place. */
    private fun replaceThroughKeyboard(
        inserted: String,
        original: String,
    ): Boolean {
        val connection = keyboardConnection() ?: return false
        val around = connection.getSurroundingText(inserted.length, 0, 0) ?: return false
        val before = around.text.substring(0, around.selectionStart.coerceIn(0, around.text.length))
        if (before != inserted) return false
        connection.deleteSurroundingText(inserted.length, 0)
        connection.commitText(original, 1, null)
        return true
    }

    private fun insertDirectly(
        node: AccessibilityNodeInfo,
        text: String,
        verifyWindowMs: Long,
    ): Insertion? {
        // Only plain input fields: there the text we read is the whole text, so writing it back
        // loses nothing. Anything else (web editors, custom views) goes through paste.
        if (node.isPassword || node.className?.toString() != "android.widget.EditText") return null
        var current = fieldText(node)
        val shown = current // what the field showed before, hint included
        var selStart = node.textSelectionStart
        var selEnd = node.textSelectionEnd
        if (selStart < 0 && current.isNotEmpty()) {
            // No cursor, yet some text: real text, or a hint the app draws as text (Telegram's
            // "Message"). Ask for the cursor at the end: a real field takes it, an empty one cannot.
            val toEnd =
                Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, current.length)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, current.length)
                }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, toEnd)
            node.refresh()
            selStart = node.textSelectionStart
            selEnd = node.textSelectionEnd
            // The cursor landed at 0: the field is empty and the text was its hint. If the app ignored
            // the request (still -1), we know nothing and leave it to paste, never overwrite blindly.
            if (selStart == 0) current = ""
        }
        // An empty field (or one showing only its hint) may report no cursor at all (-1): there is
        // nothing to lose, write from the start. Any other field without a cursor goes to paste.
        if (selStart !in 0..current.length && current.isNotEmpty()) return null
        val cursor = selStart.coerceIn(0, current.length)
        val end = if (selEnd in cursor..current.length) selEnd else cursor
        // A second dictation must not stick to the first one: a space goes in between.
        val separator = Spacing.separator(current.getOrNull(cursor - 1), text)
        val start = cursor + separator.length
        val updated = current.substring(0, cursor) + separator + text + current.substring(end)
        if (!setText(node, updated, start + text.length)) return null
        // Some apps accept the action but ignore it: only count it when the field shows a change.
        // Browsers and Keep apply it a moment later or reshape the text (line breaks), so wait a
        // little, and once the field changed at all never paste on top: that doubled the text.
        var watched = node
        val deadline = SystemClock.uptimeMillis() + verifyWindowMs
        var step = VERIFY_FIRST_STEP_MS
        while (true) {
            // The app may swap the field's view after the hint goes away: follow the focused one.
            if (!watched.refresh()) watched = findFocusedNode() ?: watched
            val now = fieldText(watched)
            if (now.startsWith(text, start) || now != shown) return Insertion(watched, start)
            if (SystemClock.uptimeMillis() >= deadline) return null
            Thread.sleep(step)
            step = (step * 2).coerceAtMost(VERIFY_MAX_STEP_MS)
        }
    }

    private fun paste(
        node: AccessibilityNodeInfo,
        text: String,
    ): Insertion? {
        val current = fieldText(node)
        val selStart = node.textSelectionStart
        val cursor = if (selStart in 0..current.length) selStart else current.length
        // A password shows dots, not its text: nothing to tell from them.
        val separator = if (node.isPassword) "" else Spacing.separator(current.getOrNull(cursor - 1), text)
        val start = cursor + separator.length
        putToClipboard(separator + text, transient = true)
        // Cleared either way: a failed paste must not leave the dictation on the clipboard.
        mainHandler.postDelayed(::clearClipboard, CLIPBOARD_CLEAR_DELAY_MS)
        if (!node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) return null
        return Insertion(node, start)
    }

    /** The field's own text; empty while it only shows its hint ("Сообщение", "Поиск"). */
    private fun fieldText(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString() ?: ""
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (node.isShowingHintText) return ""
            // Telegram and others report the grey hint ("Message") as the text of an empty
            // field without flagging it; taken for real text, it ended up before the dictation.
            val hint = node.hintText?.toString()
            if (!hint.isNullOrEmpty() && text == hint) return ""
        }
        return text
    }

    private fun setText(
        node: AccessibilityNodeInfo,
        text: String,
        cursor: Int,
    ): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val selection =
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cursor)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cursor)
            }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)
        return true
    }

    private fun clearClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }

    private companion object {
        const val CLIPBOARD_CLEAR_DELAY_MS = 250L
        const val VERIFY_SHORT_MS = 300L
        const val VERIFY_LONG_MS = 1500L
        const val VERIFY_FIRST_STEP_MS = 50L
        const val VERIFY_MAX_STEP_MS = 250L
        const val LIVE_CHECKS = 6
    }

    private fun findFocusedNode(): AccessibilityNodeInfo? {
        val service = context as? android.accessibilityservice.AccessibilityService ?: return null
        return try {
            val focused =
                service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    ?: service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

            if (focused != null && focused.isEditable && focused.isEnabled) {
                focused
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }
}
