package org.friesoft.porturl.ui.utils

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Helper for Android 17 (API 37+) Local Network Protection (`ACCESS_LOCAL_NETWORK`).
 * On API < 37, local network access is implicitly covered by `INTERNET`.
 */
fun isLocalNetworkPermissionGranted(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= 37) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_LOCAL_NETWORK
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}

/**
 * Returns a trigger function that ensures `ACCESS_LOCAL_NETWORK` has been requested on Android 17+
 * before invoking [onResult]. On API < 37 or when already granted, [onResult] is called immediately
 * with `true`.
 */
@Composable
fun rememberLocalNetworkPermissionRequester(
    onResult: (granted: Boolean) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val currentOnResult by rememberUpdatedState(onResult)
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        currentOnResult(granted)
    }

    return remember(context, launcher) {
        {
            if (Build.VERSION.SDK_INT >= 37) {
                val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
                if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
                    currentOnResult(true)
                } else {
                    launcher.launch(permission)
                }
            } else {
                currentOnResult(true)
            }
        }
    }
}
