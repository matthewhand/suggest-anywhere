package dev.suggestanywhere.localtest

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.view.inputmethod.InputConnection

/** Call only from a user's explicit action, with the same eligible visible editor still current. */
internal object ExplicitRewriteSources {
    // Bound before flattening spans. Refuse rather than rewrite only part of a selection or clip.
    private const val MAX_UTF16 = 2 * MAX_DRAFT_CODE_POINTS

    fun clipboard(context: Context, stillActive: () -> Boolean): String? = read(stillActive) {
        plainClipboardItem(context.getSystemService(ClipboardManager::class.java)?.primaryClip)
    }

    fun selection(connection: InputConnection?, stillActive: () -> Boolean): String? =
        read(stillActive) { connection?.getSelectedText(0) }

    private inline fun read(stillActive: () -> Boolean, explicitRead: () -> CharSequence?): String? {
        if (!stillActive()) return null
        val source = try { explicitRead() } catch (_: RuntimeException) { return null }
        if (!stillActive()) return null
        return boundedText(source)
    }

    internal fun plainClipboardItem(clip: ClipData?): CharSequence? {
        if (clip == null || clip.itemCount != 1 || clip.description.mimeTypeCount != 1 ||
            clip.description.getMimeType(0) != ClipDescription.MIMETYPE_TEXT_PLAIN) return null
        val item = clip.getItemAt(0)
        // Never use coerceToText(): it can open a content URI.
        if (item.uri != null || item.intent != null || item.htmlText != null) return null
        return item.text
    }

    internal fun boundedText(value: CharSequence?): String? {
        if (value == null || value.length !in 1..MAX_UTF16) return null
        return value.toString().takeIf { it.length <= MAX_UTF16 && validRewriteDraft(it) && wellFormedUtf16(it) }
    }

    private fun wellFormedUtf16(value: String): Boolean {
        var i = 0
        while (i < value.length) {
            val ch = value[i++]
            if (ch.isLowSurrogate()) return false
            if (ch.isHighSurrogate() && (i == value.length || !value[i++].isLowSurrogate())) return false
        }
        return true
    }
}
