package kr.logiswitch.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent SharedPreferences store for channel aliases, verified channel state,
 * device groups, button mappings, and external BT keyboard auto-follow settings.
 *
 * Avoids arbitrary default channel highlights: confirmedHostIndex and followTargetHostIndex
 * default to null (unconfirmed / unset) until verified via HID++ or explicitly chosen by the user.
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

    // --- Confirmed Host State (null = unconfirmed; never guessed) ---
    var confirmedHostIndex: Int?
        get() {
            val v = prefs.getInt(KEY_CONFIRMED_HOST_INDEX, -1)
            return if (v in 0..2) v else null
        }
        set(value) {
            val stored = if (value != null && value in 0..2) value else -1
            prefs.edit().putInt(KEY_CONFIRMED_HOST_INDEX, stored).apply()
        }

    /** Optional user-designated slot for THIS Android device (0..2), or null if unset. */
    var localDeviceChannelIndex: Int?
        get() {
            val v = prefs.getInt(KEY_LOCAL_DEVICE_CHANNEL, -1)
            return if (v in 0..2) v else null
        }
        set(value) {
            val stored = if (value != null && value in 0..2) value else -1
            prefs.edit().putInt(KEY_LOCAL_DEVICE_CHANNEL, stored).apply()
        }

    // --- Group & Host state ---
    var groupSwitchMode: Boolean
        get() = prefs.getBoolean(KEY_GROUP_SWITCH_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_GROUP_SWITCH_MODE, value).apply()

    var selectedGroupDeviceIds: Set<String>
        get() = prefs.getStringSet(KEY_SELECTED_GROUP_IDS, emptySet())?.toSet() ?: emptySet()
        set(value) = prefs.edit().putStringSet(KEY_SELECTED_GROUP_IDS, value.toSet()).apply()

    var primaryDeviceId: String?
        get() = prefs.getString(KEY_PRIMARY_DEVICE_ID, null)
        set(value) = prefs.edit().putString(KEY_PRIMARY_DEVICE_ID, value).apply()

    // --- Button Remapping ---
    var remapEnabled: Boolean
        get() = prefs.getBoolean(KEY_REMAP_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_REMAP_ENABLED, value).apply()

    var remapUsesGroupSwitch: Boolean
        get() = prefs.getBoolean(KEY_REMAP_GROUP_SWITCH, false)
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

    // --- HID++ 0x1B04 CID Button Remapping ---
    fun getCidAction(cid: Int): MappedAction {
        val raw = prefs.getString("$KEY_CID_PREFIX$cid", null)
        return MappedAction.fromKey(raw)
    }

    fun setCidAction(cid: Int, action: MappedAction) {
        prefs.edit().putString("$KEY_CID_PREFIX$cid", action.key).apply()
        if (action != MappedAction.NONE) {
            addKnownCid(cid)
        }
    }

    fun getKnownCids(): Set<Int> {
        return prefs.getStringSet(KEY_KNOWN_CIDS, emptySet())
            ?.mapNotNull { it.toIntOrNull() }
            ?.toSet()
            ?: emptySet()
    }

    fun addKnownCid(cid: Int) {
        val updated = getKnownCids().map { it.toString() }.toMutableSet()
        updated.add(cid.toString())
        prefs.edit().putStringSet(KEY_KNOWN_CIDS, updated).apply()
    }

    fun getAllMappedCids(): Map<Int, MappedAction> {
        val result = LinkedHashMap<Int, MappedAction>()
        for ((k, v) in prefs.all) {
            if (k.startsWith(KEY_CID_PREFIX)) {
                val cid = k.removePrefix(KEY_CID_PREFIX).toIntOrNull() ?: continue
                val act = MappedAction.fromKey(v as? String)
                if (act != MappedAction.NONE) {
                    result[cid] = act
                }
            }
        }
        return result
    }

    /**
     * Bridges legacy Android keyCode preset mappings (e.g., KEYCODE_FORWARD -> host_cycle from v0.3.0..v0.3.4)
     * into HID++ 0x1B04 CID mappings so existing users' saved button mappings execute via HID++ immediately.
     */
    fun bridgeLegacyKeyMappingsToCids(): Int {
        var bridged = 0
        for (spec in DefaultRemappableButtons.primaryMouseButtons) {
            val cid = spec.hidppCid ?: continue
            if (spec.keyCode <= 0) continue
            val existingCidAct = getCidAction(cid)
            val legacyKeyAct = getButtonAction(spec.keyCode)
            if (existingCidAct == MappedAction.NONE && legacyKeyAct != MappedAction.NONE) {
                setCidAction(cid, legacyKeyAct)
                bridged++
            }
        }
        return bridged
    }

    // --- External BT Keyboard Follow Trigger ---
    var followKeyboardEnabled: Boolean
        get() = prefs.getBoolean(KEY_FOLLOW_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_FOLLOW_ENABLED, value).apply()

    var followKeyboardAddress: String?
        get() = prefs.getString(KEY_FOLLOW_KB_ADDR, null)
        set(value) = prefs.edit().putString(KEY_FOLLOW_KB_ADDR, value).apply()

    var followKeyboardName: String
        get() = prefs.getString(KEY_FOLLOW_KB_NAME, "선택된 키보드 없음") ?: "선택된 키보드 없음"
        set(value) = prefs.edit().putString(KEY_FOLLOW_KB_NAME, value).apply()

    /**
     * Explicit target host channel (0..2) or FOLLOW_TARGET_CYCLE (3) to switch to when watched keyboard disconnects;
     * null if unset.
     */
    var followTargetHostIndex: Int?
        get() {
            val v = prefs.getInt(KEY_FOLLOW_TARGET_HOST_V2, -1)
            return if (v in 0..FOLLOW_TARGET_CYCLE) v else null
        }
        set(value) {
            val stored = if (value != null && value in 0..FOLLOW_TARGET_CYCLE) value else -1
            prefs.edit().putInt(KEY_FOLLOW_TARGET_HOST_V2, stored).apply()
        }

    var followDebounceMs: Long
        get() = prefs.getLong(KEY_FOLLOW_DEBOUNCE_MS, 1500L).coerceIn(300L, 10000L)
        set(value) = prefs.edit().putLong(KEY_FOLLOW_DEBOUNCE_MS, value.coerceIn(300L, 10000L)).apply()

    // --- External BT Keyboard Auto-Reconnect Helper (Experimental) ---
    // Defaults to ON together with followKeyboardEnabled unless explicitly toggled OFF.
    var keyboardAutoReconnectEnabled: Boolean
        get() = if (prefs.contains(KEY_KB_AUTO_RECONNECT_ENABLED)) {
            prefs.getBoolean(KEY_KB_AUTO_RECONNECT_ENABLED, false)
        } else {
            followKeyboardEnabled
        }
        set(value) = prefs.edit().putBoolean(KEY_KB_AUTO_RECONNECT_ENABLED, value).apply()

    companion object {
        const val FOLLOW_TARGET_CYCLE = 3
        val DEFAULT_CHANNEL_NAMES = listOf("채널 1", "채널 2", "채널 3")

        private const val PREFS_NAME = "logiswitch_prefs"
        private const val KEY_CHANNEL_NAME_PREFIX = "channel_name_"
        private const val KEY_CONFIRMED_HOST_INDEX = "confirmed_host_index"
        private const val KEY_LOCAL_DEVICE_CHANNEL = "local_device_channel"
        private const val KEY_GROUP_SWITCH_MODE = "group_switch_mode"
        private const val KEY_SELECTED_GROUP_IDS = "selected_group_ids"
        private const val KEY_PRIMARY_DEVICE_ID = "primary_device_id"
        private const val KEY_REMAP_ENABLED = "remap_enabled"
        private const val KEY_REMAP_GROUP_SWITCH = "remap_group_switch"
        private const val KEY_BUTTON_PREFIX = "btn_map_"
        private const val KEY_CUSTOM_KEYCODES = "custom_keycodes"
        private const val KEY_CID_PREFIX = "cid_map_"
        private const val KEY_KNOWN_CIDS = "known_cids"
        private const val KEY_FOLLOW_ENABLED = "follow_enabled"
        private const val KEY_FOLLOW_KB_ADDR = "follow_kb_addr"
        private const val KEY_FOLLOW_KB_NAME = "follow_kb_name"
        private const val KEY_FOLLOW_TARGET_HOST_V2 = "follow_target_host_v2"
        private const val KEY_FOLLOW_DEBOUNCE_MS = "follow_debounce_ms"
        private const val KEY_KB_AUTO_RECONNECT_ENABLED = "kb_auto_reconnect_enabled"
    }
}
