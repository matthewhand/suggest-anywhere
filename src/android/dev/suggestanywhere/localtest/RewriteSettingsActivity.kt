package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView

/** Selects one pair; suggestions carry both cached variants from the same cloud batch. */
class RewriteSettingsActivity : Activity() {
    private val options by lazy { RewriteOptions(this) }
    private val colors by lazy { KeyboardStyle(this) }
    private lateinit var rows: LinearLayout

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = colors.dp(16)
            setPadding(pad,pad,pad,pad)
        }
        page.addView(TextView(this).apply {
            text = "Rewrite pairs"; textSize = 24f
            androidx.core.view.ViewCompat.setAccessibilityHeading(this,true)
        })
        page.addView(TextView(this).apply {
            text = "Choose one pair. Firebase drafts both versions when you request suggestions. Switching between the versions doesn’t send another request."
        })
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(rows)
        page.addView(action("+ Add pair") { edit(null) })
        setSettingsContent(ScrollView(this).apply { addView(page) })
        renderRows()
    }

    private fun action(title: String, run: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; minHeight = colors.dp(48)
        setOnClickListener { run() }
    }

    private fun renderRows() {
        rows.removeAllViews()
        val pairs = options.pairs()
        val active = options.activePair().id
        for (pair in pairs) {
            val row = LinearLayout(this)
            rows.addView(row)
            val name = pair.first.label + " / " + pair.second.label
            row.addView(RadioButton(this).apply {
                text = name; isChecked = pair.id == active; minHeight = colors.dp(48)
                setOnClickListener { options.selectPair(pair.id); renderRows() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(action("Edit") { edit(pair) }.apply { contentDescription = "Edit $name" })
            if (pairs.size > 1) row.addView(action("−") {
                AlertDialog.Builder(this).setMessage("Remove $name?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove") { _, _ -> options.removePair(pair.id); renderRows() }
                    .show()
            }.apply { contentDescription = "Remove $name" })
        }
    }

    private fun edit(pair: RewritePair?) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(colors.dp(16),0,colors.dp(16),0)
        }
        fun input(label: String, value: String, limit: Int, multiline: Boolean): EditText {
            val heading = TextView(this).apply { text = label }
            form.addView(heading)
            return EditText(this).apply {
                id = View.generateViewId(); heading.labelFor = id
                setSingleLine(!multiline)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                    (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                filters = arrayOf(InputFilter.LengthFilter(limit))
                setText(value)
                form.addView(this)
            }
        }
        val first = input("First button name", pair?.first?.label.orEmpty(), RewriteOptions.LABEL_LIMIT, false)
        val firstDirection = input("First direction", pair?.first?.instruction.orEmpty(), 500, true)
        val second = input("Second button name", pair?.second?.label.orEmpty(), RewriteOptions.LABEL_LIMIT, false)
        val secondDirection = input("Second direction", pair?.second?.instruction.orEmpty(), 500, true)
        val dialog = AlertDialog.Builder(this).setTitle(if (pair == null) "Add rewrite pair" else "Edit rewrite pair")
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton("Cancel", null).setPositiveButton("Save",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (firstDirection.text.isBlank()) firstDirection.error = "Enter a rewrite direction"
            else if (secondDirection.text.isBlank()) secondDirection.error = "Enter a rewrite direction"
            else if (!options.savePair(pair?.id, RewriteDirection(first.text.toString(), firstDirection.text.toString()),
                    RewriteDirection(second.text.toString(), secondDirection.text.toString()))) {
                second.error = "Use two short, distinct names (up to eight pairs)"
            } else { dialog.dismiss(); renderRows() }
        }
    }
}
