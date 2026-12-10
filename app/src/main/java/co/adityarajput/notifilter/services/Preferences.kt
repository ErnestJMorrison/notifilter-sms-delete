package co.adityarajput.notifilter.services

import android.content.Context
import android.content.Context.MODE_PRIVATE
import android.content.SharedPreferences
import androidx.core.content.edit

object Preferences {
    const val SETTINGS = "settings"
    private lateinit var settings: SharedPreferences

    const val STATE = "state"
    private lateinit var state: SharedPreferences

    fun init(context: Context) {
        settings = context.getSharedPreferences(SETTINGS, MODE_PRIVATE)
        state = context.getSharedPreferences(STATE, MODE_PRIVATE)
    }

    private const val RUN_IN_FOREGROUND = "run_in_foreground"
    var runInForeground
        get() = settings.getBoolean(RUN_IN_FOREGROUND, false)
        set(value) = settings.edit { putBoolean(RUN_IN_FOREGROUND, value) }

    private const val SHOW_MISSING_PERMISSIONS_DIALOG = "show_missing_permissions_dialog"
    var showMissingPermissionsDialog
        get() = settings.getBoolean(SHOW_MISSING_PERMISSIONS_DIALOG, true)
        set(value) = settings.edit { putBoolean(SHOW_MISSING_PERMISSIONS_DIALOG, value) }

    private const val WIDGET_PREVIEW_SET_AT = "widget_preview_set_at"
    var widgetPreviewSetAt
        get() = state.getLong(WIDGET_PREVIEW_SET_AT, 0)
        set(value) = state.edit { putLong(WIDGET_PREVIEW_SET_AT, value) }

    private const val BRIGHTNESS = "brightness"
    var brightness
        get() = settings.getInt(BRIGHTNESS, 1)
        set(value) = settings.edit { putInt(BRIGHTNESS, value) }

    // region NotiFilter SMS additions
    /** 0 = not checked yet, 1 = root granted, 2 = root unavailable/denied */
    private const val ROOT_STATUS = "root_status"
    var rootStatus
        get() = state.getInt(ROOT_STATUS, 0)
        set(value) = state.edit { putInt(ROOT_STATUS, value) }

    /** Comma-separated, case-insensitive labels of the Delete button/confirmation in Google Messages */
    private const val SMS_DELETE_LABELS = "sms_delete_labels"
    const val DEFAULT_SMS_DELETE_LABELS = "Delete"
    var smsDeleteLabels: String
        get() = settings.getString(SMS_DELETE_LABELS, DEFAULT_SMS_DELETE_LABELS)
            ?.takeIf { it.isNotBlank() } ?: DEFAULT_SMS_DELETE_LABELS
        set(value) = settings.edit { putString(SMS_DELETE_LABELS, value) }
    // endregion
}
