package dev.suggestanywhere.firebase

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** Classifies editor metadata before any suggestion or capture path reads user context. */
object AndroidEditorGate {
    fun classify(
        inputType: Int?,
        imeOptions: Int,
        hasConnection: Boolean,
        markedSensitive: Boolean,
    ): EditorAccess {
        if (inputType == null || !hasConnection) return EditorAccess.NO_EDITOR
        val type = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val password = when (type) {
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            else -> false
        }
        if (password) return EditorAccess.PASSWORD
        if (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) {
            return EditorAccess.NO_PERSONALIZED_LEARNING
        }
        if (markedSensitive) return EditorAccess.SENSITIVE
        if (type != InputType.TYPE_CLASS_TEXT) return EditorAccess.UNSUPPORTED
        return when (variation) {
            InputType.TYPE_TEXT_VARIATION_NORMAL,
            InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT -> EditorAccess.ELIGIBLE
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS -> EditorAccess.SENSITIVE
            else -> EditorAccess.UNSUPPORTED
        }
    }
}
