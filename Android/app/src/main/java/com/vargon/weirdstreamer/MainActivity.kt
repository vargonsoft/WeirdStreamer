package com.vargon.weirdstreamer

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.vargon.weirdstreamer.ui.components.*
import com.vargon.weirdstreamer.ui.theme.AppTheme
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerPhoneTheme
import com.vargon.weirdstreamer.ui.theme.WeirdStreamerTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MediaViewModel by viewModels()

    private val isTv by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    @OptIn(ExperimentalTvMaterial3Api::class, ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val credentialManager = remember { CredentialManager(applicationContext) }
            var currentTheme by remember { 
                mutableStateOf(AppTheme.fromKey(credentialManager.getAppTheme()))
            }
            
            if (isTv) {
                WeirdStreamerTheme(appTheme = currentTheme) {
                    androidx.tv.material3.Surface(
                        modifier = Modifier.fillMaxSize()
                    ) {
                        MainContent(currentTheme) { theme -> currentTheme = theme }
                    }
                }
            } else {
                WeirdStreamerPhoneTheme(appTheme = currentTheme) {
                    androidx.compose.material3.Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background
                    ) {
                        MainContent(currentTheme) { theme -> currentTheme = theme }
                    }
                }
            }
        }
    }

    // Back from the background (another app, home, the TV's screensaver or standby): refresh what's shown.
    private var stopped = false

    // Every key and touch counts for the screensaver, and the one that ends it goes no further.
    override fun dispatchKeyEvent(event: android.view.KeyEvent) = viewModel.screensaver.onKey(event) || super.dispatchKeyEvent(event)

    override fun dispatchTouchEvent(event: android.view.MotionEvent) = viewModel.screensaver.onTouch(event) || super.dispatchTouchEvent(event)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        viewModel.screensaver.onFocus(hasFocus)
    }

    override fun onStop() {
        super.onStop()
        stopped = true
    }

    override fun onStart() {
        super.onStart()
        if (stopped) viewModel.returnedFromBackground()
        stopped = false
    }

    // Picture-in-picture (PhonePip): from Android 12 it opens on its own when going home.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isTv && Build.VERSION.SDK_INT < Build.VERSION_CODES.S && PhonePip.wanted) {
            PhonePip.params?.let { runCatching { enterPictureInPictureMode(it) } }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        viewModel.inPictureInPicture = isInPictureInPictureMode
        // Leaving it while stopped is the window being closed (not expanded): the viewing ends,
        // as if Back was pressed, so it saves where it was and doesn't play on unseen.
        if (!isInPictureInPictureMode && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED) {
            viewModel.selectedVideoPath?.let { viewModel.stopPlayback(it) }
        }
    }

    @OptIn(ExperimentalTvMaterial3Api::class, ExperimentalMaterial3Api::class)
    @Composable
    private fun MainContent(currentTheme: AppTheme, onThemeChanged: (AppTheme) -> Unit) {
        var showSettings by remember { mutableStateOf(false) }
        val selectedVideo = viewModel.selectedVideoPath
        val selectedImage = viewModel.selectedImagePath
        val selectedPdf = viewModel.selectedPdfPath
        UpdateChecks(viewModel)
        // Back from the background to an account with a PIN: Settings closes with what else was open.
        LaunchedEffect(viewModel.locked) { if (viewModel.locked) showSettings = false }

        // Keep screen on when viewing media
        val isViewingMedia = selectedVideo != null || selectedImage != null || selectedPdf != null || viewModel.guideOpen != null || viewModel.slideshows.playing != null
        // The screensaver keeps it on to run, and once it has run its time leaves the screen to the device.
        val saver = viewModel.screensaver
        val keepOn = (isViewingMedia || saver.keepsAwake()) && !saver.rested
        DisposableEffect(keepOn) {
            if (keepOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            onDispose {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        when {
            selectedVideo != null -> {
                if (isTv) {
                    VideoPlayer(
                        viewModel = viewModel,
                        path = selectedVideo,
                        onBack = { lastViewedPath -> viewModel.stopPlayback(lastViewedPath) }
                    )
                } else {
                    PhoneVideoPlayer(
                        viewModel = viewModel,
                        path = selectedVideo,
                        onBack = { lastViewedPath -> viewModel.stopPlayback(lastViewedPath) }
                    )
                }
            }
            selectedImage != null -> {
                if (isTv) {
                    ImageViewer(
                        viewModel = viewModel,
                        initialPath = selectedImage,
                        onBack = { lastViewedPath -> viewModel.closeImage(lastViewedPath) }
                    )
                } else {
                    PhoneImageViewer(
                        viewModel = viewModel,
                        initialPath = selectedImage,
                        onBack = { lastViewedPath -> viewModel.closeImage(lastViewedPath) }
                    )
                }
            }
            selectedPdf != null -> {
                if (isTv) {
                    PdfViewer(
                        viewModel = viewModel,
                        initialPath = selectedPdf,
                        onBack = { lastViewedPath -> viewModel.closePdf(lastViewedPath) }
                    )
                } else {
                    PhonePdfViewer(
                        viewModel = viewModel,
                        initialPath = selectedPdf,
                        onBack = { lastViewedPath -> viewModel.closePdf(lastViewedPath) }
                    )
                }
            }
            viewModel.slideshows.playing != null -> SlideshowScreen(viewModel, isTv)
            // The Guide: live channels, with a player of their own
            viewModel.guideOpen != null -> {
                if (isTv) TvGuideScreen(viewModel) else PhoneGuideScreen(viewModel)
            }
            showSettings -> {
                val credentialManager = remember { CredentialManager(applicationContext) }
                val onThemeUpdate = {
                    onThemeChanged(AppTheme.fromKey(credentialManager.getAppTheme()))
                }
                
                if (isTv) {
                    SettingsScreen(
                        viewModel = viewModel,
                        onBack = { showSettings = false },
                        onThemeChanged = onThemeUpdate
                    )
                } else {
                    PhoneSettingsScreen(
                        viewModel = viewModel,
                        onBack = { showSettings = false },
                        onThemeChanged = onThemeUpdate
                    )
                }
            }
            else -> {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                    if (isTv) {
                        MediaBrowser(
                            viewModel = viewModel,
                            onOpenSettings = { showSettings = true }
                        )
                    } else {
                        PhoneMediaBrowser(
                            viewModel = viewModel,
                            onOpenSettings = { showSettings = true }
                        )
                    }
                    UpdateBanner(isTv, onOpenSettings = { showSettings = true },
                        modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
                }
            }
        }

        // The account's PIN: chosen on the source list, or asked for again back from the background,
        // when nothing of the account shows behind it.
        if (viewModel.locked) {
            val cover = if (isTv) androidx.tv.material3.MaterialTheme.colorScheme.background
                else androidx.compose.material3.MaterialTheme.colorScheme.background
            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()
                .background(cover.copy(alpha = 1f)))
        }
        if (isTv) TvPinPrompt(viewModel) else PhonePinPrompt(viewModel)
        Screensaver(viewModel, isTv, reload = showSettings)
    }
}
