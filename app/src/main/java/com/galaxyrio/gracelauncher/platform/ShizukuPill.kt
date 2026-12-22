package com.galaxyrio.gracelauncher.platform

import android.content.Context
import android.content.pm.PackageManager
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper

/**
 * Writes Hide gesture pill directly through a running Shizuku shell, so the
 * setting stays usable while HyperOS hides its own control for third-party
 * default launchers.
 */
internal object ShizukuPill {
    const val PERMISSION_REQUEST_CODE = 4107

    fun isAvailable(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasPermission(): Boolean = runCatching {
        if (!Shizuku.pingBinder()) return@runCatching false
        Shizuku.isPreV11() || Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestPermission() {
        runCatching {
            if (Shizuku.pingBinder() && !Shizuku.isPreV11()) Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
        }
    }

    fun addPermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.addRequestPermissionResultListener(listener) }
    }

    fun removePermissionListener(listener: Shizuku.OnRequestPermissionResultListener) {
        runCatching { Shizuku.removeRequestPermissionResultListener(listener) }
    }

    fun setPillHidden(context: Context, hidden: Boolean): Boolean = runCatching {
        if (!isAvailable() || !hasPermission()) return@runCatching false
        val binder = Shizuku.getBinder() ?: return@runCatching false
        val service = IShizukuService.Stub.asInterface(ShizukuBinderWrapper(binder))
        val command = arrayOf("settings", "put", "global", "hide_gesture_line", if (hidden) "1" else "0")
        val remote = service.newProcess(command, null, null)
        val exit = remote.waitFor()
        if (exit != 0) GestureDiag.log(context, "shizuku hide_gesture_line exit=$exit")
        exit == 0 && GestureNavigationService.isGesturePillHidden(context) == hidden
    }.onFailure {
        GestureDiag.log(context, "shizuku hide_gesture_line failed", it)
    }.getOrDefault(false)
}
