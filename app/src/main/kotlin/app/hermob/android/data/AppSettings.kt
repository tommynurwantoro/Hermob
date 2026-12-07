package app.hermob.android.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Device-only preferences. Nothing secret lives here, and nothing here is sent anywhere. */
class AppSettings(context: Context) {
    enum class Theme { SYSTEM, LIGHT, DARK }

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val themeFlow = MutableStateFlow(
        Theme.entries.firstOrNull { it.name == prefs.getString(KEY_THEME, null) } ?: Theme.SYSTEM
    )
    val theme: StateFlow<Theme> = themeFlow

    fun setTheme(theme: Theme) {
        prefs.edit().putString(KEY_THEME, theme.name).apply()
        themeFlow.value = theme
    }

    private val notificationsFlow = MutableStateFlow(prefs.getBoolean(KEY_NOTIFICATIONS, false))
    /** The user's wish. Whether Android allows it is a separate question, checked when posting. */
    val notifications: StateFlow<Boolean> = notificationsFlow

    fun setNotifications(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS, enabled).apply()
        notificationsFlow.value = enabled
    }

    // ---- agent faces: a local choice per (gateway, profile), never sent anywhere ----

    private val avatarPrefs = context.getSharedPreferences("avatars", Context.MODE_PRIVATE)

    fun avatars(): Map<String, String> = avatarPrefs.all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap()

    fun setAvatar(key: String, encoded: String?) {
        avatarPrefs.edit().apply { if (encoded == null) remove(key) else putString(key, encoded) }.apply()
    }

    fun forgetAvatars(keyPrefix: String) {
        val editor = avatarPrefs.edit()
        avatarPrefs.all.keys.filter { it.startsWith(keyPrefix) }.forEach(editor::remove)
        editor.apply()
    }

    // ---- home page: tile order per gateway and the gateway shown last. Local only. ----

    private val homePrefs = context.getSharedPreferences("home", Context.MODE_PRIVATE)

    /** Profile names in the owner's order. Profile names never contain a line break. */
    fun agentOrder(connectionId: String): List<String> =
        homePrefs.getString("order|$connectionId", null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    fun setAgentOrder(connectionId: String, names: List<String>) {
        homePrefs.edit().putString("order|$connectionId", names.joinToString("\n")).apply()
    }

    fun forgetAgentOrder(connectionId: String) {
        homePrefs.edit().remove("order|$connectionId").apply()
    }

    fun lastGateway(): String? = homePrefs.getString("last_gateway", null)

    fun setLastGateway(connectionId: String?) {
        homePrefs.edit().apply { if (connectionId == null) remove("last_gateway") else putString("last_gateway", connectionId) }.apply()
    }

    private companion object {
        const val KEY_THEME = "theme"
        const val KEY_NOTIFICATIONS = "notifications"
    }
}
