package com.johnw.emberfin.profiles

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.johnw.emberfin.data.LocalNetwork

/**
 * Asks for the local network permission (Android 17 and newer) where it's missing, then runs
 * [onAnswer] whatever the answer was: servers on the internet work without it. Runs [onAnswer]
 * straight away when there's nothing to ask.
 */
@Composable
fun rememberLocalNetworkRequest(onAnswer: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val answer by rememberUpdatedState(onAnswer)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { answer() }
    return remember(context, launcher) {
        { if (LocalNetwork.isMissing(context)) launcher.launch(LocalNetwork.PERMISSION) else answer() }
    }
}

/**
 * For the "Allow access" button after a refusal: asks again, or opens the app's system settings
 * when Android no longer shows the question (it stops after two refusals). [onAllowed] runs once
 * access is there, from either.
 */
@Composable
fun rememberLocalNetworkFix(onAllowed: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val allowed by rememberUpdatedState(onAllowed)
    var inSettings by rememberSaveable { mutableStateOf(false) }
    var couldAsk by rememberSaveable { mutableStateOf(false) }

    fun canAsk() = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, LocalNetwork.PERMISSION)

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            granted -> allowed()
            // Refused without a question: only the system settings can change it now.
            !couldAsk && !canAsk() -> {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                try {
                    context.startActivity(intent)
                    inSettings = true
                } catch (_: ActivityNotFoundException) {
                    // No such screen on this TV; the message stays up.
                }
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (inSettings) {
            inSettings = false
            if (!LocalNetwork.isMissing(context)) allowed()
        }
    }
    return {
        if (LocalNetwork.isMissing(context)) {
            couldAsk = canAsk()
            launcher.launch(LocalNetwork.PERMISSION)
        } else {
            allowed()
        }
    }
}
