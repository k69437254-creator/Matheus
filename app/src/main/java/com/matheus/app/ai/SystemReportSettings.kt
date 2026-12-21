package com.matheus.app.ai

import android.content.Context
import com.matheus.app.ai.workshop.WorkshopMessage

/**
 * «تقرير النظام» (the long system-report cards in the workshop chat,
 * headed «⚙ تقرير النظام») is DISABLED by default at Aram's request:
 * it neither shows nor is generated automatically until he enables it
 * from Settings with this persisted switch. The feature itself is kept
 * intact — enabling the switch restores the exact previous behaviour,
 * and already-saved report messages reappear.
 */
object SystemReportSettings {
    private const val PREFS = "matheux_settings"
    private const val KEY = "system_report_enabled"

    /** Default: disabled (false) until Aram turns it on in Settings. */
    const val DEFAULT_ENABLED = false

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY, DEFAULT_ENABLED)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY, enabled).commit()
    }

    /**
     * A message is a system report when it is a long system-authored
     * card (the «⚙ تقرير النظام» rendering). Short system notes are
     * ordinary chat notices, not reports, and stay visible.
     */
    fun isSystemReport(message: WorkshopMessage): Boolean =
        message.authorId == "system" && message.text.length > 180

    /** Whether [message] may be shown under the current setting. */
    fun shouldShow(message: WorkshopMessage, enabled: Boolean): Boolean =
        enabled || !isSystemReport(message)
}
