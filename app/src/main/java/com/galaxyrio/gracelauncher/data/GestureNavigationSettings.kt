package com.galaxyrio.gracelauncher.data

import android.content.Context
import android.content.SharedPreferences

internal data class GestureNavigationSettings(
    val enabled: Boolean = false,
    val backEdges: Boolean = true,
    val bottomEdge: Boolean = true,
    val appSwitching: Boolean = false,
    val haptics: Boolean = true,
) {
    companion object {
        const val PREFS_NAME = "gesture_navigation"
    }
}

internal object GestureNavigationStore {
    private const val KEY_ENABLED = "enabled"
    private const val KEY_BACK_EDGES = "back_edges"
    private const val KEY_BOTTOM_EDGE = "bottom_edge"
    private const val KEY_APP_SWITCHING = "app_switching"
    private const val KEY_HAPTICS = "haptics"

    fun load(context: Context): GestureNavigationSettings {
        val prefs = preferences(context)
        return GestureNavigationSettings(
            enabled = prefs.getBoolean(KEY_ENABLED, false),
            backEdges = prefs.getBoolean(KEY_BACK_EDGES, true),
            bottomEdge = prefs.getBoolean(KEY_BOTTOM_EDGE, true),
            appSwitching = prefs.getBoolean(KEY_APP_SWITCHING, false),
            haptics = prefs.getBoolean(KEY_HAPTICS, true),
        )
    }

    fun save(context: Context, settings: GestureNavigationSettings) {
        preferences(context).edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putBoolean(KEY_BACK_EDGES, settings.backEdges)
            .putBoolean(KEY_BOTTOM_EDGE, settings.bottomEdge)
            .putBoolean(KEY_APP_SWITCHING, settings.appSwitching)
            .putBoolean(KEY_HAPTICS, settings.haptics)
            .apply()
    }

    fun registerListener(
        context: Context,
        listener: (GestureNavigationSettings) -> Unit,
    ): SharedPreferences.OnSharedPreferenceChangeListener {
        val prefs = preferences(context)
        val callback = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> listener(load(context)) }
        prefs.registerOnSharedPreferenceChangeListener(callback)
        return callback
    }

    fun unregisterListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        preferences(context).unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun preferences(context: Context): SharedPreferences = context.applicationContext
        .getSharedPreferences(GestureNavigationSettings.PREFS_NAME, Context.MODE_PRIVATE)
}
