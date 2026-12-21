package kr.logiswitch.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent SharedPreferences store for channel aliases, device groups,
 * button mappings, and external BT keyboard ("한무무") auto-follow settings.
 */
class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // --- Channel Aliases (Easy-Switch 1 / 2 / 3) ---
    fun getChannelName(index: Int): String {
        val safe = index.coerceIn(0, 2)
        val saved = prefs.getString("$KEY_CHANNEL_NAME_PREFIX$safe", null)?.trim()
        return if (saved.isNullOrEmpty()) DEFAULT_CHANNEL_NAMES[safe] else saved
    }

    fun setChannelName(index: Int, name: String) {
        val safe = index.coerceIn(0, 2)
        val trimmed = name.trim()
        val value = trimmed.ifEmpty { DEFAULT_CHANNEL_NAMES[safe] }
        prefs.edit().putString("$KEY_CHANNEL_NAME_PREFIX$safe", value).apply()
    }

    fun getAllChannelNames(): List<String> = listOf(
        getChannelName(0),
        getChannelName(1),
        getChannelName(2)
    )

    // --- Group & Host state ---
    var groupSwitchMode: Boolean
        get() = prefs.getBoolean(KEY_GROUP_SWITCH_MODE, true)
        set(value) = prefs.edit().putBoolean(KEY_GROUP_SWITCH_MODE, value).apply()

    var selectedGroupDeviceIds: Set<String>
        get() = prefs.getStringSet(KEY_SELECTED_GROUP_IDS, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_SELECTED_GROUP_IDS, value.toSet()).apply()

    var primaryDeviceId: String?
        get() = prefs.getString(KEY_PRIMARY_DEVICE_ID, null)
        set(value) = prefs.edit().putString(KEY_PRIMARY_DEVICE_ID, value).apply()

    var lastActiveHostIndex: Int
        get() = prefs.getInt(KEY_LAST_HOST_INDEX, 0).coerceIn(0, 2)
        set(value) = prefs.edit().putInt(KEY_LAST_HOST_INDEX, value.coerceIn(0, 2)).apply()

    // --- Button Remapping ---
    var remapEnabled: Boolean
        get() = prefs.getBoolean(KEY_REMAP_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_REMAP_ENABLED, value).apply()

    var remapUsesGroupSwitch: Boolean
        get() = prefs.getBoolean(KEY_REMAP_GROUP_SWITCH, true)
        set(value) = prefs.edit().putBoolean(KEY_REMAP_GROUP_SWITCH, value).apply()

    fun getButtonAction(keyCode: Int): MappedAction {
        val raw = prefs.getString("$KEY_BUTTON_PREFIX$keyCode", null)
        return MappedAction.fromKey(raw)
    }

    fun setButtonAction(keyCode: Int, action: MappedAction) {
        prefs.edit().putString("$KEY_BUTTON_PREFIX$keyCode", action.key).apply()
    }

    fun getCustomKeyCodes(): Set<Int> {
        return prefs.getStringSet(KEY_CUSTOM_KEYCODES, emptySet())
            ?.mapNotNull { it.toIntOrNull() }
            ?.toSet()
            ?: emptySet()
    }

    fun addCustomKeyCode(keyCode: Int) {
        val updated = getCustomKeyCodes().map { it.toString() }.toMutableSet()
        updated.add(keyCode.toString())
        prefs.edit().putStringSet(KEY_CUSTOM_KEYCODES, updated).apply()
    }

    // --- External BT Keyboard (한무무) Follow Trigger ---
    var followKeyboardEnabled: Boolean
        get() = prefs.getBoolean(KEY_FOLLOW_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_FOLLOW_ENABLED, value).apply()

    var followKeyboardAddress: String?
        get() = prefs.getString(KEY_FOLLOW_KB_ADDR, null)
        set(value) = prefs.edit().putString(KEY_FOLLOW_KB_ADDR, value).apply()

    var followKeyboardName: String
        get() = prefs.getString(KEY_FOLLOW_KB_NAME, "선택된 키보드 없음") ?: "선택된 키보드 없음"
        set(value) = prefs.edit().putString(KEY_FOLLOW_KB_NAME, value).apply()

    var followTargetHostIndex: Int
        get() = prefs.getInt(KEY_FOLLOW_TARGET_HOST, 0).coerceIn(0, 2)
        set(value) = prefs.edit().putInt(KEY_FOLLOW_TARGET_HOST, value.coerceIn(0, 2)).apply()

    var followDebounceMs: Long
        get() = prefs.getLong(KEY_FOLLOW_DEBOUNCE_MS, 1500L).coerceIn(300L, 10000L)
        set(value) = prefs.edit().putLong(KEY_FOLLOW_DEBOUNCE_MS, value.coerceIn(300L, 10000L)).apply()

    companion object {
        val DEFAULT_CHANNEL_NAMES = listOf("회사 PC", "폴드8", "탭 S9 울트라")

        private const val PREFS_NAME = "logiswitch_prefs"
        private const val KEY_CHANNEL_NAME_PREFIX = "channel_name_"
        private const val KEY_GROUP_SWITCH_MODE = "group_switch_mode"
        private const val KEY_SELECTED_GROUP_IDS = "selected_group_ids"
        private const val KEY_PRIMARY_DEVICE_ID = "primary_device_id"
        private const val KEY_LAST_HOST_INDEX = "last_host_index"
        private const val KEY_REMAP_ENABLED = "remap_enabled"
        private const val KEY_REMAP_GROUP_SWITCH = "remap_group_switch"
        private const val KEY_BUTTON_PREFIX = "btn_map_"
        private const val KEY_CUSTOM_KEYCODES = "custom_keycodes"
        private const val KEY_FOLLOW_ENABLED = "follow_enabled"
        private const val KEY_FOLLOW_KB_ADDR = "follow_kb_addr"
        private const val KEY_FOLLOW_KB_NAME = "follow_kb_name"
        private const val KEY_FOLLOW_TARGET_HOST = "follow_target_host"
        private const val KEY_FOLLOW_DEBOUNCE_MS = "follow_debounce_ms"
    }
}
