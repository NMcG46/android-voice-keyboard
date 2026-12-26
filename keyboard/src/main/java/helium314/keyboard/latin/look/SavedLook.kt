// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.look

import android.content.SharedPreferences
import androidx.annotation.StringRes
import androidx.core.content.edit
import helium314.keyboard.keyboard.KeyboardTheme
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import org.json.JSONArray
import org.json.JSONObject

/** How the keys look, all in one: colors, font, shape. What [values] leaves out is as the keyboard comes. */
class SavedLook(val name: String, val values: Map<String, Any>) {

    /** Changes only looks, never sizes, sounds or what the keyboard does. */
    fun use(prefs: SharedPreferences) = prefs.edit {
        KEYS.forEach { key ->
            when (val value = values[key]) {
                is String -> putString(key, value)
                is Float -> putFloat(key, value)
                is Int -> putInt(key, value)
                is Boolean -> putBoolean(key, value)
                else -> remove(key)
            }
        }
    }

    fun toJson(): JSONObject = JSONObject().put(NAME, name).put(VALUES, JSONObject().also { json ->
        // a type in front, as JSON doesn't tell 1 from 1.0
        values.forEach { (key, value) -> json.put(key, value.javaClass.simpleName.first() + value.toString()) }
    })

    companion object {
        private const val NAME = "name"
        private const val VALUES = "values"

        internal val KEYS = listOf(
            Settings.PREF_THEME_COLORS, Settings.PREF_THEME_COLORS_NIGHT, Settings.PREF_THEME_KEY_BORDERS,
            Settings.PREF_KEY_BORDER_RADIUS, Settings.PREF_KEY_BORDER_RADIUS_FUNCTIONAL, Settings.PREF_KEY_BORDER_RADIUS_ACTION,
            Settings.PREF_LOOK_FONT, Settings.PREF_LOOK_FONT_WEIGHT, Settings.PREF_KEY_GAP_SIDE, Settings.PREF_KEY_GAP_ROW,
            Settings.PREF_KEY_OPACITY, Settings.PREF_KEY_DEPTH, Settings.PREF_KEY_OUTLINE,
        )

        /** What the keyboard looks like now. */
        fun now(prefs: SharedPreferences, name: String): SavedLook {
            val all = prefs.all
            return SavedLook(name, KEYS.mapNotNull { key -> all[key]?.let { key to it } }.toMap())
        }

        fun fromJson(json: JSONObject): SavedLook {
            val values = json.optJSONObject(VALUES) ?: JSONObject()
            return SavedLook(json.optString(NAME), KEYS.mapNotNull { key ->
                val saved = values.optString(key).ifEmpty { return@mapNotNull null }
                val text = saved.drop(1)
                val value: Any? = when (saved.first()) {
                    'S' -> text
                    'F' -> text.toFloatOrNull()
                    'I' -> text.toIntOrNull()
                    'B' -> text.toBooleanStrictOrNull()
                    else -> null
                }
                value?.let { key to it }
            }.toMap())
        }

        fun mine(prefs: SharedPreferences): List<SavedLook> {
            val saved = prefs.getString(Settings.PREF_MY_LOOKS, null) ?: return emptyList()
            val array = runCatching { JSONArray(saved) }.getOrNull() ?: return emptyList()
            return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::fromJson) }
        }

        fun save(prefs: SharedPreferences, looks: List<SavedLook>) =
            prefs.edit { putString(Settings.PREF_MY_LOOKS, JSONArray(looks.map { it.toJson() }).toString()) }
    }
}

/** The looks that come with the keyboard. */
enum class ReadyLook(@StringRes val title: Int, val values: Map<String, Any>) {
    START(R.string.look_start, emptyMap()),
    PILLS(R.string.look_pills, look(KeyboardTheme.THEME_PASTEL, corner = 25f, side = 1.2f, row = 1.1f)),
    RAISED(R.string.look_raised, look(KeyboardTheme.THEME_APP, corner = 9f, depth = 2.5f, row = 1.3f, weight = KeyboardFont.BOLD)),
    TYPEWRITER(R.string.look_typewriter, look(KeyboardTheme.THEME_SAND, KeyboardFont.TYPEWRITER, corner = 25f, depth = 2f, side = 1.5f, row = 1.4f)),
    PAPER(R.string.look_paper, look(KeyboardTheme.THEME_CLEAN_LIGHT, KeyboardFont.SERIF, borders = false)),
    FOREST(R.string.look_forest, look(KeyboardTheme.THEME_FOREST, corner = 14f, depth = 1.5f, row = 1.2f)),
    MIDNIGHT(R.string.look_midnight, look(KeyboardTheme.THEME_PURE_BLACK, corner = 12f, outline = 1f)),
    ARCADE(R.string.look_arcade, look(KeyboardTheme.THEME_DEEP_SEA, KeyboardFont.CODE, corner = 0f, depth = 3f, row = 1.4f, weight = KeyboardFont.BOLD));
}

private fun look(
    theme: String, font: KeyboardFont = KeyboardFont.APP, corner: Float? = null, side: Float? = null, row: Float? = null,
    depth: Float? = null, outline: Float? = null, weight: Int? = null, borders: Boolean = true
): Map<String, Any> = buildMap {
    put(Settings.PREF_THEME_COLORS, theme)
    put(Settings.PREF_THEME_COLORS_NIGHT, theme)
    put(Settings.PREF_LOOK_FONT, font.key)
    if (!borders) put(Settings.PREF_THEME_KEY_BORDERS, false)
    if (corner != null) {
        put(Settings.PREF_KEY_BORDER_RADIUS, corner)
        // round keys are round everywhere anyway
        if (corner < 25f) {
            put(Settings.PREF_KEY_BORDER_RADIUS_FUNCTIONAL, corner)
            put(Settings.PREF_KEY_BORDER_RADIUS_ACTION, corner)
        }
    }
    side?.let { put(Settings.PREF_KEY_GAP_SIDE, it) }
    row?.let { put(Settings.PREF_KEY_GAP_ROW, it) }
    depth?.let { put(Settings.PREF_KEY_DEPTH, it) }
    outline?.let { put(Settings.PREF_KEY_OUTLINE, it) }
    weight?.let { put(Settings.PREF_LOOK_FONT_WEIGHT, it) }
}
