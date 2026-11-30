package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Configures rewrite buttons only; the IME decides whether a button tap needs a cloud request. */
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
            text = "Rewrite buttons"; textSize = 24f
            androidx.core.view.ViewCompat.setAccessibilityHeading(this,true)
        })
        page.addView(TextView(this).apply {
            text = "Shorter and Longer use the draft’s existing versions. A style button sends the displayed draft and its instruction to Firebase when you tap it."
        })
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(rows)
        page.addView(action("Add custom button") { edit(null) })
        setSettingsContent(ScrollView(this).apply { addView(page) })
        renderRows()
    }

    private fun action(title: String, run: () -> Unit) = Button(this).apply {
        text = title; isAllCaps = false; minHeight = colors.dp(48)
        setOnClickListener { run() }
    }

    private fun renderRows() {
        rows.removeAllViews()
        for (option in options.all()) {
            val row = LinearLayout(this)
            rows.addView(row)
            row.addView(CheckBox(this).apply {
                text = option.label; isChecked = option.enabled; minHeight = colors.dp(48)
                setOnCheckedChangeListener { _, checked -> options.enable(option.id, checked) }
            },LinearLayout.LayoutParams(0, -2, 1f))
            if (!option.local) row.addView(action("Edit") { edit(option) }.apply {
                contentDescription = "Edit " + option.label
            })
        }
    }

    private fun edit(option: RewriteOption?) {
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
        val label = input("Button label", option?.label.orEmpty(), RewriteOptions.LABEL_LIMIT, false)
        val instruction = input("Rewrite instruction", option?.instruction.orEmpty(), 500, true)
        val builder = AlertDialog.Builder(this).setTitle(if (option == null) "Add custom button" else "Edit rewrite button")
            .setView(ScrollView(this).apply { addView(form) })
            .setNegativeButton("Cancel", null).setPositiveButton("Save",null)
        if (option?.custom == true) builder.setNeutralButton("Remove") { _,_ -> options.remove(option.id); renderRows() }
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (instruction.text.isBlank()) instruction.error = "Enter a rewrite instruction"
            else if (!options.save(option?.id,label.text.toString(),instruction.text.toString())) label.error = "Use a short, distinct button label"
            else { dialog.dismiss(); renderRows() }
        }
    }
}
