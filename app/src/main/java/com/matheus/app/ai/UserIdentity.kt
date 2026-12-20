package com.matheus.app.ai

import android.content.Context
import com.matheus.app.ai.workshop.UserNameRules

/**
 * Item 7 (batch 14): the user's confirmed real name. First launch asks
 * him to confirm it; agents then address him by that name everywhere.
 * Existing data is preserved: the structured speaker id stays
 * `user:aram` (keys/conversations/memory untouched) and the default
 * name remains آرام until he confirms/edits it in Settings.
 */
object UserIdentity {
    private const val PREFS = "matheus_user_identity"
    private const val KEY_NAME = "confirmed_name"
    private const val KEY_CONFIRMED = "name_confirmed"

    @Volatile
    var name: String = UserNameRules.DEFAULT_NAME
        private set

    @Volatile
    var confirmed: Boolean = false
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        name = prefs.getString(KEY_NAME, null)
            ?.let { UserNameRules.validate(it) } ?: UserNameRules.DEFAULT_NAME
        confirmed = prefs.getBoolean(KEY_CONFIRMED, false)
    }

    /** Returns the saved name, or null when [raw] is not a valid name. */
    fun confirm(context: Context, raw: String): String? {
        val valid = UserNameRules.validate(raw) ?: return null
        name = valid
        confirmed = true
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_NAME, valid)
            .putBoolean(KEY_CONFIRMED, true)
            .apply()
        return valid
    }
}
