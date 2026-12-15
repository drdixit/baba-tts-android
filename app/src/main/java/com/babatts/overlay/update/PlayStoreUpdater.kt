package com.babatts.overlay.update

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Coordinates official Google Play In-App Updates and falls back to the Google Play Store
 * listing when Play In-App Updates are unavailable (for example, debug or sideloaded builds).
 */
class PlayStoreUpdater(
    context: Context,
    private val updateLauncher: ActivityResultLauncher<IntentSenderRequest>,
    private val isUiActive: () -> Boolean,
    private val onUpdateDownloaded: () -> Unit
) {
    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(context.applicationContext)
    private var listenerRegistered = false
    private var downloadedPromptedInSession = false

    private val installStateListener = InstallStateUpdatedListener { state ->
        if (state.installStatus() == InstallStatus.DOWNLOADED && isUiActive()) {
            downloadedPromptedInSession = true
            onUpdateDownloaded()
        }
    }

    fun startListening() {
        if (!listenerRegistered) {
            appUpdateManager.registerListener(installStateListener)
            listenerRegistered = true
        }
    }

    fun stopListening() {
        if (listenerRegistered) {
            appUpdateManager.unregisterListener(installStateListener)
            listenerRegistered = false
        }
    }

    fun checkForUpdates(
        isCaptureActive: () -> Boolean,
        onBusy: () -> Unit,
        onUpToDate: () -> Unit,
        onPlayStoreFallback: () -> Unit
    ) {
        if (isCaptureActive()) {
            onBusy()
            return
        }
        downloadedPromptedInSession = false
        appUpdateManager.appUpdateInfo
            .addOnSuccessListener { info ->
                if (!isUiActive()) return@addOnSuccessListener
                when {
                    info.installStatus() == InstallStatus.DOWNLOADED -> {
                        downloadedPromptedInSession = true
                        onUpdateDownloaded()
                    }
                    info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE -> {
                        startSupportedFlow(info, onPlayStoreFallback)
                    }
                    info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS -> {
                        if (!startFlow(info, AppUpdateType.IMMEDIATE)) {
                            onPlayStoreFallback()
                        }
                    }
                    else -> onUpToDate()
                }
            }
            .addOnFailureListener {
                if (isUiActive()) onPlayStoreFallback()
            }
    }

    fun resumePendingUpdateIfNeeded(isCaptureActive: () -> Boolean) {
        appUpdateManager.appUpdateInfo.addOnSuccessListener { info ->
            if (!isUiActive()) return@addOnSuccessListener
            if (info.installStatus() == InstallStatus.DOWNLOADED) {
                if (!downloadedPromptedInSession) {
                    downloadedPromptedInSession = true
                    onUpdateDownloaded()
                }
            } else if (!isCaptureActive() &&
                info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
            ) {
                startFlow(info, AppUpdateType.IMMEDIATE)
            }
        }
    }

    fun completeUpdate() {
        appUpdateManager.completeUpdate()
    }

    private fun startSupportedFlow(info: AppUpdateInfo, onUnavailable: () -> Unit) {
        val started = when {
            info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> startFlow(info, AppUpdateType.FLEXIBLE)
            info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> startFlow(info, AppUpdateType.IMMEDIATE)
            else -> false
        }
        if (!started) onUnavailable()
    }

    private fun startFlow(info: AppUpdateInfo, updateType: Int): Boolean {
        return try {
            appUpdateManager.startUpdateFlowForResult(
                info,
                updateLauncher,
                AppUpdateOptions.newBuilder(updateType).build()
            )
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        fun openPlayStore(context: Context): Boolean {
            val packageName = context.packageName
            val marketUri = Uri.parse("market://details?id=$packageName")
            val candidates = listOf(
                Intent(Intent.ACTION_VIEW, marketUri)
                    .setPackage("com.android.vending")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                Intent(Intent.ACTION_VIEW, marketUri)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            for (intent in candidates) {
                try {
                    context.startActivity(intent)
                    return true
                } catch (_: ActivityNotFoundException) {
                    // Try the next URI/handler.
                }
            }
            return false
        }
    }
}
