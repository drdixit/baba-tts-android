package com.babatts.overlay.ui.preview

import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.babatts.overlay.R
import com.babatts.overlay.capture.FrameFit
import com.babatts.overlay.capture.ScreenCaptureManager
import com.babatts.overlay.databinding.ViewStreamPreviewCardBinding
import com.babatts.overlay.service.FloatingOverlayService
import com.babatts.overlay.ui.DualKawaseGlassDrawable

/**
 * Coordinates the inline Stream Preview card, fullscreen preview dialog, overlay pref listener,
 * and single-owner [PreviewCameraController] lifecycle. The inline camera stays open while the
 * Go Live tab is showing, even when the card is scrolled off screen, so scrolling never blanks it.
 */
class StreamPreviewController(
    private val activity: ComponentActivity,
    private val cardBinding: ViewStreamPreviewCardBinding,
    private val overlayPrefs: SharedPreferences,
    private val host: Host
) : DefaultLifecycleObserver {

    interface Host {
        fun buildPreviewInputs(
            inlineCollapsed: Boolean,
            fullscreenOpen: Boolean,
            bubbleShowMessage: Boolean,
            micLevel: Float
        ): PreviewInputs

        fun onPreviewPipMoved(posX: Float, posY: Float, isFinal: Boolean)
        fun onPreviewCycleTheme()
        fun onPreviewPickFit(fit: FrameFit)
        fun onPreviewRequestCameraPermission()
    }

    private var lifecycleStarted = false
    private var isReleased = false
    private var isExpanded = ScreenCaptureManager.getPrefs(activity).getBoolean(PREF_INLINE_EXPANDED, true)
    private var bubbleShowMessage = true
    private var micLevel = 0f
    private var wantFullscreenOnStart = false
    private var isUpdatingControls = false

    private var fullscreenDialog: StreamPreviewFullscreenDialog? = null
    private val capturePrefs = ScreenCaptureManager.getPrefs(activity)

    private val cameraController = PreviewCameraController(activity) {
        updateUiOnly()
    }

    private val overlayPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == FloatingOverlayService.PREF_X ||
            key == FloatingOverlayService.PREF_Y ||
            key == FloatingOverlayService.PREF_FONT_SIZE ||
            key == FloatingOverlayService.PREF_FONT_STYLE ||
            key == FloatingOverlayService.PREF_ENABLE_YOUTUBE
        ) {
            refresh()
        }
    }

    init {
        activity.lifecycle.addObserver(this)
        cardBinding.viewStreamPreview.setSizingMode(inlineCap = true)
        cameraController.attachTextureViews(
            inlineView = cardBinding.viewStreamPreview.cameraTextureView,
            fullscreenView = null
        )

        cardBinding.viewStreamPreview.onPipMoved = { x, y, final ->
            host.onPreviewPipMoved(x, y, final)
        }
        cardBinding.viewStreamPreview.onBubbleTapped = {
            toggleBubbleMode()
        }
        cardBinding.viewStreamPreview.onPipPlaceholderTapped = { st ->
            if (st is PreviewCameraState.NeedsPermission) {
                host.onPreviewRequestCameraPermission()
            }
        }
        cardBinding.viewStreamPreview.onPipRetryTapped = {
            retryCamera()
        }
        cardBinding.viewStreamPreview.onOverlayVisibilityChanged = { visibleFrac ->
            if (!isReleased) {
                bindDetails(currentInputs(), visibleFrac)
            }
        }

        cardBinding.rowStreamPreviewToggle.setOnClickListener {
            isExpanded = !isExpanded
            capturePrefs.edit { putBoolean(PREF_INLINE_EXPANDED, isExpanded) }
            refresh()
        }
        cardBinding.btnStreamPreviewFullscreen.setOnClickListener {
            openFullscreen()
        }
        cardBinding.btnStreamPreviewBubbleMode.setOnClickListener {
            toggleBubbleMode()
        }
        cardBinding.btnStreamPreviewTheme.setOnClickListener {
            host.onPreviewCycleTheme()
        }
        cardBinding.toggleStreamPreviewFit.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || isUpdatingControls) return@addOnButtonCheckedListener
            host.onPreviewPickFit(if (checkedId == R.id.btn_stream_preview_fill) FrameFit.FILL else FrameFit.FIT)
        }

        applyCollapsedUi()
    }

    fun restoreState(savedInstanceState: Bundle?) {
        if (savedInstanceState == null) return
        if (savedInstanceState.containsKey(STATE_INLINE_EXPANDED)) {
            isExpanded = savedInstanceState.getBoolean(STATE_INLINE_EXPANDED, isExpanded)
        }
        bubbleShowMessage = savedInstanceState.getBoolean(STATE_BUBBLE_SHOW_MESSAGE, true)
        wantFullscreenOnStart = savedInstanceState.getBoolean(STATE_FULLSCREEN_OPEN, false)
        applyCollapsedUi()
    }

    fun saveState(outState: Bundle) {
        outState.putBoolean(STATE_INLINE_EXPANDED, isExpanded)
        outState.putBoolean(STATE_BUBBLE_SHOW_MESSAGE, bubbleShowMessage)
        outState.putBoolean(STATE_FULLSCREEN_OPEN, fullscreenDialog?.isShowing == true || wantFullscreenOnStart)
    }

    override fun onStart(owner: LifecycleOwner) {
        lifecycleStarted = true
        cameraController.registerDisplayListener()
        overlayPrefs.registerOnSharedPreferenceChangeListener(overlayPrefListener)
        if (wantFullscreenOnStart && fullscreenDialog == null) {
            wantFullscreenOnStart = false
            openFullscreen()
        }
        refresh()
    }

    override fun onStop(owner: LifecycleOwner) {
        lifecycleStarted = false
        overlayPrefs.unregisterOnSharedPreferenceChangeListener(overlayPrefListener)
        refresh()
        cameraController.unregisterDisplayListener()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        release()
    }

    fun onConfigurationChanged() {
        cameraController.applyActiveTransform()
        refresh()
    }

    fun updateMicLevel(level: Float) {
        if (isReleased) return
        val next = level.coerceIn(0f, 1f)
        if (kotlin.math.abs(next - micLevel) < 0.04f) return
        micLevel = next
        if (!lifecycleStarted) return
        val inputs = currentInputs()
        bindDetails(inputs, cardBinding.viewStreamPreview.lastOverlayVisibleFraction())
    }

    fun updatePipPositionOnly(posX: Float, posY: Float) {
        if (isReleased) return
        cardBinding.viewStreamPreview.updatePipPositionOnly(posX, posY)
        val dlg = fullscreenDialog
        if (dlg != null && dlg.isShowing) {
            dlg.compositionView.updatePipPositionOnly(posX, posY)
        }
    }

    fun refresh() {
        if (isReleased) return
        val inputs = currentInputs()
        val cameraState = PreviewCameraPolicy.decide(inputs)
        cameraController.reconcile(cameraState, inputs.mirror)
        bindUi(inputs, cameraState)
    }

    /** Hard gate guaranteeing no preview Camera2 session remains open before ScreenCaptureService starts. */
    fun awaitCameraReleased(then: () -> Unit) {
        if (isReleased) {
            then()
            return
        }
        cameraController.awaitCameraReleased(then)
    }

    fun openFullscreen() {
        if (isReleased || activity.isFinishing || activity.isDestroyed) return
        val existing = fullscreenDialog
        if (existing != null && existing.isShowing) return
        val dlg = StreamPreviewFullscreenDialog(
            context = activity,
            callbacks = object : StreamPreviewFullscreenDialog.Callbacks {
                override fun onPipMoved(posX: Float, posY: Float, isFinal: Boolean) {
                    host.onPreviewPipMoved(posX, posY, isFinal)
                }

                override fun onToggleBubbleMode() = toggleBubbleMode()
                override fun onCycleTheme() = host.onPreviewCycleTheme()
                override fun onPickFit(fit: FrameFit) = host.onPreviewPickFit(fit)
                override fun onPlaceholderAction(state: PreviewCameraState) {
                    if (state is PreviewCameraState.NeedsPermission) {
                        host.onPreviewRequestCameraPermission()
                    }
                }

                override fun onRetryCamera() = retryCamera()

                override fun onDialogShown(dialog: StreamPreviewFullscreenDialog) {
                    if (isReleased) {
                        dialog.dismiss()
                        return
                    }
                    cameraController.attachTextureViews(
                        inlineView = cardBinding.viewStreamPreview.cameraTextureView,
                        fullscreenView = dialog.compositionView.cameraTextureView
                    )
                    refresh()
                }

                override fun onDialogDismissed(dialog: StreamPreviewFullscreenDialog) {
                    if (fullscreenDialog === dialog) {
                        fullscreenDialog = null
                    }
                    cameraController.detachFullscreenTextureView()
                    if (!isReleased) {
                        refresh()
                    }
                }
            }
        )
        fullscreenDialog = dlg
        dlg.show()
        refresh()
    }

    fun closeFullscreen() {
        wantFullscreenOnStart = false
        fullscreenDialog?.dismiss()
        fullscreenDialog = null
    }

    fun release() {
        if (isReleased) return
        isReleased = true
        closeFullscreen()
        overlayPrefs.unregisterOnSharedPreferenceChangeListener(overlayPrefListener)
        cameraController.releaseImmediately()
        cardBinding.viewStreamPreview.releaseDrawables()
    }

    private fun toggleBubbleMode() {
        if (isReleased) return
        bubbleShowMessage = !bubbleShowMessage
        refresh()
    }

    private fun retryCamera() {
        if (isReleased) return
        val inputs = currentInputs()
        val state = PreviewCameraPolicy.decide(inputs)
        cameraController.retryError(state, inputs.mirror)
        bindUi(inputs, state)
    }

    private fun updateUiOnly() {
        if (isReleased) return
        val inputs = currentInputs()
        val state = PreviewCameraPolicy.decide(inputs)
        bindUi(inputs, state)
    }

    private fun currentInputs(): PreviewInputs = host.buildPreviewInputs(
        inlineCollapsed = !isExpanded,
        fullscreenOpen = fullscreenDialog?.isShowing == true,
        bubbleShowMessage = bubbleShowMessage,
        micLevel = micLevel
    )

    private fun bindUi(inputs: PreviewInputs, cameraState: PreviewCameraState) {
        applyCollapsedUi()
        val inlineFeed = cameraController.feedStateFor(PreviewSurfaceTarget.INLINE, cameraState)
        if (isExpanded) {
            cardBinding.viewStreamPreview.bind(
                inputs = inputs,
                cameraState = cameraState,
                feedState = inlineFeed,
                target = PreviewSurfaceTarget.INLINE
            )
            cardBinding.viewStreamPreview.contentDescription = activity.getString(
                R.string.cd_stream_preview_stage,
                if (inputs.orientation.isVertical) "9:16" else "16:9"
            )
        }

        bindDetails(inputs, cardBinding.viewStreamPreview.lastOverlayVisibleFraction(), inlineFeed)

        val dlg = fullscreenDialog
        if (dlg != null && dlg.isShowing) {
            val fullFeed = cameraController.feedStateFor(PreviewSurfaceTarget.FULLSCREEN, cameraState)
            dlg.bind(
                inputs = inputs,
                cameraState = cameraState,
                feedState = fullFeed,
                statusTag = CompositionMath.previewStatusTag(inputs.status.state, inputs.mode),
                infoLine = infoLine(inputs)
            )
        }
    }

    /** Info line, status tag, Fit/Fill, the two buttons and the warning line under the stage. */
    private fun bindDetails(
        inputs: PreviewInputs,
        bubbleVisibleFraction: Float,
        feedState: PreviewCameraController.LiveFeedState =
            cameraController.feedStateFor(PreviewSurfaceTarget.INLINE, PreviewCameraPolicy.decide(inputs))
    ) {
        setTextIfChanged(cardBinding.textStreamPreviewInfo, infoLine(inputs))

        val tag = CompositionMath.previewStatusTag(inputs.status.state, inputs.mode)
        setTextIfChanged(cardBinding.textStreamPreviewStatus, activity.getString(statusTagLabel(tag)))
        val (tagBg, tagText) = when (tag) {
            PreviewStatusTag.LIVE, PreviewStatusTag.LIVE_REC -> R.color.baba_live_soft to R.color.baba_live_text
            PreviewStatusTag.REC -> R.color.baba_green_soft to R.color.baba_green_text
            PreviewStatusTag.NOT_LIVE,
            PreviewStatusTag.STARTING,
            PreviewStatusTag.RECONNECTING -> R.color.baba_surface_inset to R.color.baba_text_secondary
        }
        cardBinding.textStreamPreviewStatus.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(activity, tagBg))
        cardBinding.textStreamPreviewStatus.setTextColor(ContextCompat.getColor(activity, tagText))

        isUpdatingControls = true
        cardBinding.toggleStreamPreviewFit.check(
            if (inputs.fit == FrameFit.FILL) R.id.btn_stream_preview_fill else R.id.btn_stream_preview_fit
        )
        isUpdatingControls = false
        val fitEnabled = inputs.fitUiEnabled
        cardBinding.toggleStreamPreviewFit.isEnabled = fitEnabled
        cardBinding.toggleStreamPreviewFit.alpha = if (fitEnabled) 1f else 0.55f
        cardBinding.btnStreamPreviewFit.isEnabled = fitEnabled
        cardBinding.btnStreamPreviewFill.isEnabled = fitEnabled

        cardBinding.btnStreamPreviewBubbleMode.setText(bubbleModeLabel(inputs))
        val theme = currentTheme(inputs)
        setTextIfChanged(cardBinding.btnStreamPreviewTheme, theme.name)
        cardBinding.btnStreamPreviewTheme.iconTint = ColorStateList.valueOf(theme.orbPrimary or 0xFF000000.toInt())

        val warning = CompositionMath.previewWarning(inputs.overlayVisibleInPreview, bubbleVisibleFraction, feedState)
        val warningRes = warningLabel(warning)
        if (warningRes == null) {
            cardBinding.textStreamPreviewWarning.visibility = View.GONE
        } else {
            setTextIfChanged(cardBinding.textStreamPreviewWarning, activity.getString(warningRes))
            cardBinding.textStreamPreviewWarning.visibility = View.VISIBLE
        }
    }

    private fun applyCollapsedUi() {
        cardBinding.streamPreviewContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE
        cardBinding.iconStreamPreviewChevron.rotation = if (isExpanded) 180f else 0f
        ViewCompat.setStateDescription(
            cardBinding.rowStreamPreviewToggle,
            activity.getString(if (isExpanded) R.string.cd_state_expanded else R.string.cd_state_collapsed)
        )
    }

    private fun infoLine(inputs: PreviewInputs): String = CompositionMath.formatPreviewInfoLine(
        orientation = inputs.orientation,
        quality = inputs.quality,
        cameraShown = inputs.cameraSwitchOn && inputs.cameraHardware && inputs.apiSupported,
        facing = inputs.facing,
        micEnabled = inputs.micEnabled,
        micVolumePercent = inputs.micVolumePercent
    )

    private fun setTextIfChanged(view: TextView, text: CharSequence) {
        // Avoid needless relayouts of the card on every refresh (e.g. mic level ticks).
        if (view.text?.toString() != text.toString()) view.text = text
    }

    companion object Labels {
        private const val PREF_INLINE_EXPANDED = "stream_preview_expanded"
        private const val STATE_INLINE_EXPANDED = "state_stream_preview_expanded"
        private const val STATE_BUBBLE_SHOW_MESSAGE = "state_stream_preview_bubble_msg"
        private const val STATE_FULLSCREEN_OPEN = "state_stream_preview_fullscreen"

        @StringRes
        fun statusTagLabel(tag: PreviewStatusTag): Int = when (tag) {
            PreviewStatusTag.NOT_LIVE -> R.string.stream_preview_status_not_live
            PreviewStatusTag.STARTING -> R.string.stream_preview_status_starting
            PreviewStatusTag.LIVE -> R.string.stream_preview_status_live
            PreviewStatusTag.LIVE_REC -> R.string.stream_preview_status_live_rec
            PreviewStatusTag.REC -> R.string.stream_preview_status_rec
            PreviewStatusTag.RECONNECTING -> R.string.stream_preview_status_reconnecting
        }

        @StringRes
        fun warningLabel(warning: PreviewWarning): Int? = when (warning) {
            PreviewWarning.NONE -> null
            PreviewWarning.BUBBLE_CROPPED -> R.string.stream_preview_warning_bubble_cropped
            PreviewWarning.CAMERA_BUSY -> R.string.stream_preview_warning_camera_busy
        }

        /** The bubble-mode button names the mode a tap switches to. */
        @StringRes
        fun bubbleModeLabel(inputs: PreviewInputs): Int =
            if (inputs.bubbleShowMessage) R.string.stream_preview_mode_idle else R.string.stream_preview_mode_show_chat

        fun currentTheme(inputs: PreviewInputs): DualKawaseGlassDrawable.GlassTheme {
            val themes = DualKawaseGlassDrawable.CHAT_THEMES
            return themes[((inputs.bubbleThemeIndex % themes.size) + themes.size) % themes.size]
        }
    }
}
