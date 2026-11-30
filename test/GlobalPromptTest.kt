package dev.suggestanywhere.localtest

import android.content.SharedPreferences
import dev.suggestanywhere.firebase.Instruction
import java.lang.reflect.Proxy

fun main() {
    val stored = mutableMapOf<String,String>()
    val type = SharedPreferences::class.java
    val prefs = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, call, args ->
        when (call.name) {
            "getString" -> stored[args[0] as String] ?: args[1]
            "edit" -> {
                val draft = stored.toMutableMap()
                val editor = SharedPreferences.Editor::class.java
                Proxy.newProxyInstance(editor.classLoader, arrayOf(editor)) { self, operation, params ->
                    when (operation.name) {
                        "putString" -> { draft[params[0] as String] = params[1] as String; self }
                        "remove" -> { draft.remove(params[0] as String); self }
                        "apply" -> { stored.clear(); stored.putAll(draft); null }
                        else -> error(operation.name)
                    }
                }
            }
            else -> error(call.name)
        }
    } as SharedPreferences
    val settings = GlobalPrompt(prefs)
    check(settings.customInstruction() == null)
    check(!settings.save("  ") && settings.customInstruction() == null)
    check(settings.save("  Wrap up this thread. ") && settings.customInstruction() == "Wrap up this thread.")
    check(GlobalPrompt(prefs).customInstruction() == "Wrap up this thread.")
    check(!settings.save("X".repeat(501)) && settings.customInstruction() == "Wrap up this thread.")
    check(settings.save(Instruction.Default.text) && settings.customInstruction() == null)
    check(settings.recents() == listOf("Wrap up this thread."))
    settings.clearHistory()
    check(settings.recents().isEmpty())
    check(!settings.selectRecent("never saved"))
    println("PASS local prompt default, valid/invalid save, persistence across instances, reset")
}
