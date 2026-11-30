package dev.suggestanywhere.localtest

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

internal class PrivateFirebaseOptions(
    val projectId: String,
    val appId: String,
    val androidApiKey: String,
    val ownerConfirmedSpark: Boolean,
) {
    companion object {
        const val FILE_NAME = "competition-firebase.json"
        const val MAX_SIZE = 16_384

        fun parse(raw: String, packageName: String, requireSpark: Boolean = true): PrivateFirebaseOptions? {
            if (raw.length > MAX_SIZE) return null
            return try {
                JsonReader(StringReader(raw)).use { reader ->
                    reader.strictness = Strictness.STRICT
                    val fields = mutableMapOf<String, String>()
                    var spark = false
                    var sawPlan = false
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        if (name == "ownerConfirmedSpark") {
                            if (sawPlan || reader.peek() != JsonToken.BOOLEAN) return null
                            sawPlan = true
                            spark = reader.nextBoolean()
                        } else {
                            if (name !in STRING_KEYS || name in fields || reader.peek() != JsonToken.STRING) return null
                            fields[name] = reader.nextString()
                        }
                    }
                    reader.endObject()
                    if (reader.peek() != JsonToken.END_DOCUMENT || !sawPlan || (requireSpark && !spark) || fields.keys != STRING_KEYS) return null
                    val projectId = fields.getValue("projectId")
                    val appId = fields.getValue("appId")
                    val key = fields.getValue("androidApiKey")
                    if (fields.getValue("packageName") != packageName ||
                        !projectId.matches(PROJECT_ID) || !appId.matches(APP_ID) || !key.matches(API_KEY)
                    ) return null
                    PrivateFirebaseOptions(projectId, appId, key, spark)
                }
            } catch (_: Exception) {
                null
            }
        }

        private val STRING_KEYS = setOf("packageName", "projectId", "appId", "androidApiKey")
        private val PROJECT_ID = Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")
        private val APP_ID = Regex("1:[0-9]+:android:[0-9a-f]+")
        private val API_KEY = Regex("AIza[A-Za-z0-9_-]{35}")
    }
}
