@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.galaxyrio.gracelauncher.ui.settings

import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.galaxyrio.gracelauncher.R
import com.galaxyrio.gracelauncher.data.GestureNavigationSettings
import com.galaxyrio.gracelauncher.data.GestureNavigationStore
import com.galaxyrio.gracelauncher.platform.GestureNavigationService
import com.galaxyrio.gracelauncher.platform.ShizukuPill
import com.galaxyrio.gracelauncher.ui.components.LauncherIcon
import com.galaxyrio.gracelauncher.ui.components.LauncherSymbol
import rikka.shizuku.Shizuku

@Composable
internal fun DeviceSpecificSettingsScreen(onBack: () -> Unit, navigate: (SettingsPage) -> Unit) {
    SettingsScaffold(stringResource(R.string.settings_device_specific), "device_specific", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsActionItem(
                    stringResource(R.string.gesture_navigation_title),
                    stringResource(R.string.settings_hyperos_gesture_navigation_summary),
                    0, 1, "device_specific_gesture_navigation",
                    leading = { LauncherIcon(LauncherSymbol.Gesture) },
                ) { navigate(SettingsPage.GestureNavigation) }
            }
        }
    }
}

@Composable
internal fun GestureNavigationSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var settings by remember { mutableStateOf(GestureNavigationStore.load(context)) }
    var serviceEnabled by remember { mutableStateOf(GestureNavigationService.isEnabled(context)) }
    var usageAccess by remember { mutableStateOf(GestureNavigationService.hasUsageAccess(context)) }
    var gestureNavigationActive by remember { mutableStateOf(GestureNavigationService.isGestureNavigation(context)) }
    var pillHidden by remember { mutableStateOf(GestureNavigationService.isGesturePillHidden(context)) }
    var canHidePill by remember { mutableStateOf(GestureNavigationService.canHideGesturePill(context)) }
    var shizukuAvailable by remember { mutableStateOf(ShizukuPill.isAvailable()) }
    var shizukuGranted by remember { mutableStateOf(ShizukuPill.hasPermission()) }
    var pendingPillHidden by remember { mutableStateOf<Boolean?>(null) }
    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                settings = GestureNavigationStore.load(context)
                serviceEnabled = GestureNavigationService.isEnabled(context)
                usageAccess = GestureNavigationService.hasUsageAccess(context)
                gestureNavigationActive = GestureNavigationService.isGestureNavigation(context)
                pillHidden = GestureNavigationService.isGesturePillHidden(context)
                canHidePill = GestureNavigationService.canHideGesturePill(context)
                shizukuAvailable = ShizukuPill.isAvailable()
                shizukuGranted = ShizukuPill.hasPermission()
            }
        }
        lifecycle.addObserver(observer)
        val listener = GestureNavigationStore.registerListener(context) { settings = it }
        val shizukuListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
            Handler(Looper.getMainLooper()).post {
                shizukuGranted = grantResult == PackageManager.PERMISSION_GRANTED
                val pending = pendingPillHidden
                if (shizukuGranted && pending != null) {
                    if (ShizukuPill.setPillHidden(context, pending)) pillHidden = pending
                    pendingPillHidden = null
                }
            }
        }
        ShizukuPill.addPermissionListener(shizukuListener)
        onDispose {
            lifecycle.removeObserver(observer)
            GestureNavigationStore.unregisterListener(context, listener)
            ShizukuPill.removePermissionListener(shizukuListener)
        }
    }
    fun update(transform: (GestureNavigationSettings) -> GestureNavigationSettings) {
        val next = transform(settings)
        val guarded = next.copy(
            enabled = if (settings.enabled) next.enabled else next.enabled && serviceEnabled,
            appSwitching = if (settings.appSwitching) next.appSwitching else next.appSwitching && usageAccess,
        )
        settings = guarded
        GestureNavigationStore.save(context, guarded)
    }
    SettingsScaffold(stringResource(R.string.gesture_navigation_title), "gesture_navigation", onBack) { padding ->
        SettingsList(padding) {
            item {
                SettingsFeatureBanner(
                    stringResource(R.string.gesture_navigation_enable),
                    settings.enabled,
                    "gesture_navigation_enabled",
                    enabled = serviceEnabled || settings.enabled,
                ) { enabled -> update { it.copy(enabled = enabled) } }
            }
            item { SettingsHeading(stringResource(R.string.gesture_navigation_setup)) }
            item {
                SettingsActionItem(
                    stringResource(R.string.gesture_navigation_accessibility_service),
                    stringResource(
                        if (serviceEnabled) R.string.gesture_navigation_service_active
                        else R.string.gesture_navigation_service_inactive,
                    ),
                    0, 2, "gesture_navigation_accessibility",
                    leading = { LauncherIcon(LauncherSymbol.Gesture) },
                ) { GestureNavigationService.openAccessibilitySettings(context) }
            }
            item {
                SettingsActionItem(
                    stringResource(R.string.gesture_navigation_system_navigation),
                    stringResource(
                        if (gestureNavigationActive) R.string.gesture_navigation_system_navigation_on
                        else R.string.gesture_navigation_system_navigation_off,
                    ),
                    1, 2, "gesture_navigation_system",
                    leading = { LauncherIcon(LauncherSymbol.Settings) },
                ) { GestureNavigationService.openNavigationModeSettings(context) }
            }
            item { SettingsHeading(stringResource(R.string.gesture_navigation_gestures)) }
            item {
                SettingsToggleItem(
                    stringResource(R.string.gesture_navigation_edge_back),
                    stringResource(R.string.gesture_navigation_edge_back_summary),
                    settings.backEdges, 0, 4, "gesture_navigation_edge_back",
                ) { enabled -> update { it.copy(backEdges = enabled) } }
            }
            item {
                SettingsToggleItem(
                    stringResource(R.string.gesture_navigation_bottom_edge),
                    stringResource(R.string.gesture_navigation_bottom_edge_summary),
                    settings.bottomEdge, 1, 4, "gesture_navigation_bottom_edge",
                ) { enabled -> update { it.copy(bottomEdge = enabled) } }
            }
            item {
                SettingsToggleItem(
                    stringResource(R.string.gesture_navigation_app_switch),
                    stringResource(R.string.gesture_navigation_app_switch_summary),
                    settings.appSwitching, 2, 4, "gesture_navigation_app_switch",
                    enabled = usageAccess || settings.appSwitching,
                ) { enabled -> update { it.copy(appSwitching = enabled) } }
            }
            item {
                SettingsToggleItem(
                    stringResource(R.string.gesture_navigation_haptics),
                    stringResource(R.string.gesture_navigation_haptics_summary),
                    settings.haptics, 3, 4, "gesture_navigation_haptics",
                ) { enabled -> update { it.copy(haptics = enabled) } }
            }
            if (!usageAccess) {
                item {
                    SettingsActionItem(
                        stringResource(R.string.gesture_navigation_usage_access),
                        stringResource(R.string.gesture_navigation_usage_access_summary),
                        0, 1, "gesture_navigation_usage_access",
                        leading = { LauncherIcon(LauncherSymbol.Search) },
                    ) { GestureNavigationService.openUsageAccessSettings(context) }
                }
            }
            item {
                val canWritePill = canHidePill || shizukuGranted
                val pillWritable = canWritePill || shizukuAvailable
                SettingsToggleItem(
                    stringResource(R.string.gesture_navigation_hide_pill),
                    stringResource(
                        when {
                            canHidePill -> R.string.gesture_navigation_hide_pill_summary
                            shizukuGranted -> R.string.gesture_navigation_hide_pill_shizuku
                            shizukuAvailable -> R.string.gesture_navigation_hide_pill_shizuku_request
                            else -> R.string.gesture_navigation_hide_pill_requires_access
                        },
                    ),
                    pillHidden, 0, 1, "gesture_navigation_hide_pill",
                    enabled = pillWritable,
                ) { hidden ->
                    if (canWritePill) {
                        val written = if (canHidePill) {
                            GestureNavigationService.setGesturePillHidden(context, hidden)
                        } else {
                            ShizukuPill.setPillHidden(context, hidden)
                        }
                        if (written) pillHidden = hidden
                    } else {
                        pendingPillHidden = hidden
                        ShizukuPill.requestPermission()
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
