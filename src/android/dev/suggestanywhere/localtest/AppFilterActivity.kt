package dev.suggestanywhere.localtest

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.*

/** Edits where suggestions are offered; this policy does not constrain Android's projection capture. */
class AppFilterActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val policy = SuggestionApps(this)
        var mode = state?.getString("mode")?.let(AppMode::valueOf) ?: policy.mode()
        val selected = (state?.getStringArrayList("packages") ?: policy.selected()).toMutableSet()
        val pad = (16 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        layout.addView(TextView(this).apply { text = "Suggestion apps"; textSize = 22f })
        layout.addView(TextView(this).apply {
            text = "App selection controls where the keyboard offers suggestions, and Android screen sharing can still capture your entire display."
        })
        val modes = RadioGroup(this)
        layout.addView(modes)
        val choose = Button(this).apply { isAllCaps = false }
        fun update() {
            choose.text = "Choose apps (" + selected.size + ")"
            choose.isEnabled = mode != AppMode.ALL
        }
        for (item in AppMode.entries) modes.addView(RadioButton(this).apply {
            id = View.generateViewId()
            text = item.title
            isChecked = item == mode
            setOnClickListener { mode = item; update() }
        })
        layout.addView(choose)
        update()
        choose.setOnClickListener {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val names = mutableMapOf<String, String>()
            for (result in packageManager.queryIntentActivities(intent, 0)) {
                val pkg = result.activityInfo.packageName
                if (pkg != packageName) names[pkg] = result.loadLabel(packageManager).toString()
            }
            // Keep saved entries editable even when their apps no longer appear in the launcher query.
            for (pkg in selected) names.putIfAbsent(pkg, pkg)
            val apps = names.entries.sortedWith(compareBy({ it.value.lowercase() }, { it.key }))
            val labels = apps.map { if (it.key == it.value) it.key else it.value + "\n" + it.key }.toTypedArray()
            val pending = selected.toMutableSet()
            val dialog = AlertDialog.Builder(this).setTitle("Choose apps")
            if (apps.isEmpty()) dialog.setMessage("No launchable apps found.")
            else dialog.setMultiChoiceItems(labels, BooleanArray(apps.size) { apps[it].key in pending }) { _, i, checked ->
                if (checked) pending.add(apps[i].key) else pending.remove(apps[i].key)
            }
            dialog.setNegativeButton("Cancel", null).setPositiveButton("Done") { _, _ ->
                selected.clear(); selected.addAll(pending); update()
            }.show()
        }
        layout.addView(Button(this).apply {
            text = "Save"; isAllCaps = false
            setOnClickListener {
                if (policy.save(mode, selected)) finish()
                else Toast.makeText(context, "Could not save app settings", Toast.LENGTH_SHORT).show()
            }
        })
        layout.addView(Button(this).apply { text = "Cancel"; isAllCaps = false; setOnClickListener { finish() } })
        saveDraft = { bundle -> bundle.putString("mode", mode.name); bundle.putStringArrayList("packages", ArrayList(selected)) }
        setSettingsContent(ScrollView(this).apply { addView(layout) })
    }
    private lateinit var saveDraft: (Bundle) -> Unit
    override fun onSaveInstanceState(state: Bundle) { super.onSaveInstanceState(state); saveDraft(state) }
}
