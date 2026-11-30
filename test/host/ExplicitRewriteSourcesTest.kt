package dev.suggestanywhere.localtest

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.inputmethod.BaseInputConnection
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
class ExplicitRewriteSourcesTest {
    @Test fun clipboardAcceptsOnlyOnePlainTextItemAndNeverCoercesUris() {
        val text = ClipData.newPlainText("label", "Selected words")
        assertEquals("Selected words", ExplicitRewriteSources.plainClipboardItem(text))
        text.addItem(ClipData.Item("another"))
        assertNull(ExplicitRewriteSources.plainClipboardItem(text))
        val uri = Uri.parse("content://com.example.private/unopened")
        val disguisedUri = ClipData("label", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN),
            ClipData.Item("fallback", null, null, uri))
        assertNull(ExplicitRewriteSources.plainClipboardItem(disguisedUri))
        val disguisedIntent = ClipData("label", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN),
            ClipData.Item("fallback", null, Intent(Intent.ACTION_VIEW), null))
        assertNull(ExplicitRewriteSources.plainClipboardItem(disguisedIntent))
        assertNull(ExplicitRewriteSources.plainClipboardItem(ClipData.newHtmlText("label", "plain", "<b>html</b>")))
    }

    @Test fun selectionRequiresActiveEditorBothBeforeAndAfterReading() {
        var reads = 0
        var active = true
        var blurDuringRead = false
        val conn = object : BaseInputConnection(View(RuntimeEnvironment.getApplication()), false) {
            override fun getSelectedText(flags: Int): CharSequence {
                assertEquals(0, flags)
                reads++
                if (blurDuringRead) active = false
                return "actual selection"
            }
        }
        assertNull(ExplicitRewriteSources.selection(conn) { false })
        assertEquals(0, reads)
        assertEquals("actual selection", ExplicitRewriteSources.selection(conn) { active })
        blurDuringRead = true
        assertNull(ExplicitRewriteSources.selection(conn) { active })
        assertEquals(2, reads)
    }

    @Test fun textIsBoundedAndValidatedBeforeRequest() {
        val emoji = String(Character.toChars(0x1f600))
        assertEquals(emoji.repeat(1200), ExplicitRewriteSources.boundedText(emoji.repeat(1200)))
        assertNull(ExplicitRewriteSources.boundedText(emoji.repeat(1201)))
        assertNull(ExplicitRewriteSources.boundedText("a".repeat(1201)))
        assertNull(ExplicitRewriteSources.boundedText(" \t "))
        assertNull(ExplicitRewriteSources.boundedText("abc\uD800"))
        assertNull(ExplicitRewriteSources.boundedText("\uDC00xyz"))
        assertEquals(" abc ", ExplicitRewriteSources.boundedText(" abc "))
    }

    @Test fun processTextRequiresCallerSourceAndExplicitWritableFlag() {
        fun source() = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")
            .putExtra(Intent.EXTRA_PROCESS_TEXT, "Selected words")
        assertNull(ProcessTextRewriteSource.fromIntent(source(), false))
        assertEquals(ProcessTextRewriteSource("Selected words", true), ProcessTextRewriteSource.fromIntent(
            source().putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false), true))
        assertFalse(ProcessTextRewriteSource.fromIntent(source(), true)!!.canReplace)
        assertFalse(ProcessTextRewriteSource.fromIntent(
            source().putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, "false"), true)!!.canReplace)
        assertFalse(ProcessTextRewriteSource.fromIntent(
            source().putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true), true)!!.canReplace)
        assertNull(ProcessTextRewriteSource.fromIntent(source().setAction(Intent.ACTION_SEND), true))
        assertNull(ProcessTextRewriteSource.fromIntent(source().setType("text/html"), true))
        assertNull(ProcessTextRewriteSource.fromIntent(source().setDataAndType(
            Uri.parse("file:///unopened"), "text/plain"), true))
        assertNull(ProcessTextRewriteSource.fromIntent(source().apply {
            clipData = ClipData.newPlainText("other", "extra")
        }, true))
        assertNull(ProcessTextRewriteSource.fromIntent(source().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), true))
        assertNull(ProcessTextRewriteSource.fromIntent(Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"), true))
    }
}
