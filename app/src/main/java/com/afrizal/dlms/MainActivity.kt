package com.afrizal.dlms

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.delay
import org.json.JSONObject

private const val DLMS_URL = "https://appassets.androidplatform.net/assets/index.html"
private const val MOBILE_URL = "https://m.youtube.com"
private const val DESKTOP_URL = "https://www.youtube.com"
private const val DESKTOP_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

class MainActivity : ComponentActivity() {
    private var showSplash by mutableStateOf(true)
    private var youtubeTab by mutableStateOf(false)
    private var desktop by mutableStateOf(false)
    private var landscape by mutableStateOf(false)
    private var audioBridgeOn by mutableStateOf(false)
    private var ytMutedByDlms = true
    private var currentYtUrl by mutableStateOf(MOBILE_URL)
    private var fullView by mutableStateOf<View?>(null)
    private var fullCallback: WebChromeClient.CustomViewCallback? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var dlmsReady = false

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            fileCallback?.onReceiveValue(
                WebChromeClient.FileChooserParams.parseResult(it.resultCode, it.data)
            )
            fileCallback = null
        }

    private val audioPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            val granted = result[Manifest.permission.RECORD_AUDIO] == true ||
                ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                launchMediaProjectionPrompt()
            } else {
                notifyCaptureState(false, "Izin mikrofon/audio dibutuhake kanggo bridge Android")
            }
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            if (res.resultCode == Activity.RESULT_OK && res.data != null) {
                val svcIntent = Intent(this, AudioCaptureService::class.java).apply {
                    action = AudioCaptureService.ACTION_START
                    putExtra(AudioCaptureService.EXTRA_RESULT_CODE, res.resultCode)
                    putExtra(AudioCaptureService.EXTRA_DATA, res.data)
                    putExtra(AudioCaptureService.EXTRA_CAPTURE_ALL, true)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(svcIntent)
                } else {
                    startService(svcIntent)
                }
            } else {
                notifyCaptureState(false, "Izin capture suara YouTube dibatalake")
            }
        }

    private lateinit var dlms: WebView
    private lateinit var youtube: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AudioCaptureService.onStateChanged = { active, message ->
            audioBridgeOn = active
            notifyCaptureState(active, message)
        }
        AudioCaptureService.onPcmFrame = { base64, sampleRate, rms ->
            if (dlmsReady) {
                dlms.post {
                    dlms.evaluateJavascript(
                        "window.dlmsNativeBridge&&window.dlmsNativeBridge.pushPcm('$base64',$sampleRate,$rms);",
                        null
                    )
                }
            }
        }

        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        dlms = newWebView().apply {
            addJavascriptInterface(DlmsBridge(), "AndroidDLMS")
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                    assets.shouldInterceptRequest(request.url)

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    dlmsReady = true
                    notifyCaptureState(
                        AudioCaptureService.isRunning,
                        if (AudioCaptureService.isRunning) "Suara YouTube nyambung menyang IN A–D DLMS!"
                        else "Siap • Pencet YT→IN nang ndhuwur kanggo njupuk suara"
                    )
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val url = request.url
                    val host = url.host?.lowercase() ?: return false
                    if (!request.isForMainFrame) return false
                    if (host.endsWith("youtube.com") || host == "youtu.be") {
                        openYouTubeInternal(url.toString())
                        return true
                    }
                    return false
                }
            }
            loadUrl(DLMS_URL)
        }

        youtube = newWebView().apply {
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val scheme = request.url.scheme?.lowercase() ?: return true
                    return scheme != "http" && scheme != "https"
                }

                override fun doUpdateVisitedHistory(
                    view: WebView,
                    url: String?,
                    isReload: Boolean
                ) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (!url.isNullOrBlank()) syncYouTubeUrl(url)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    super.onPageFinished(view, url)
                    if (!url.isNullOrBlank()) syncYouTubeUrl(url)
                    applyYouTubeMuteState()
                }
            }
            loadUrl(MOBILE_URL)
        }

        setContent {
            var splashProgress by remember { mutableFloatStateOf(0f) }

            LaunchedEffect(Unit) {
                val totalMs = 10_000L
                val stepMs = 100L
                var elapsed = 0L
                while (elapsed < totalMs) {
                    splashProgress = (elapsed.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
                    delay(stepMs)
                    elapsed += stepMs
                }
                splashProgress = 1f
                showSplash = false
            }

            BackHandler {
                when {
                    showSplash -> {}
                    fullView != null -> fullCallback?.onCustomViewHidden()
                    youtubeTab && youtube.canGoBack() -> youtube.goBack()
                    youtubeTab -> youtubeTab = false
                    else -> finish()
                }
            }

            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .safeDrawingPadding()
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        TabButton("DLMS", !youtubeTab) { youtubeTab = false }
                        TabButton("YOUTUBE", youtubeTab) { youtubeTab = true }
                        TabButton(
                            if (audioBridgeOn) "YT→IN: ON" else "YT→IN: OFF",
                            audioBridgeOn,
                            activeColor = Color(0xFFE11D48)
                        ) {
                            if (audioBridgeOn) stopAudioCapture() else requestAudioCapture()
                        }
                        TabButton(
                            if (landscape) "PORT" else "LAND",
                            landscape,
                            activeColor = Color(0xFF2563EB)
                        ) {
                            toggleOrientation()
                        }
                        if (youtubeTab) {
                            TabButton(if (desktop) "DESK" else "MOB", false) { toggleMode() }
                        }
                    }
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        AndroidView(
                            factory = { dlms },
                            modifier = Modifier.fillMaxSize(),
                            update = {
                                it.visibility = if (youtubeTab) View.INVISIBLE else View.VISIBLE
                            }
                        )
                        AndroidView(
                            factory = { youtube },
                            modifier = Modifier.fillMaxSize(),
                            update = {
                                it.visibility = if (youtubeTab) View.VISIBLE else View.INVISIBLE
                            }
                        )
                    }
                }
                fullView?.let { v ->
                    key(v) {
                        AndroidView(
                            factory = { v },
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black)
                        )
                    }
                }
                if (showSplash) {
                    SplashOverlay(progress = splashProgress)
                }
            }
        }
    }

    @Composable
    private fun SplashOverlay(progress: Float) {
        val infiniteTransition = rememberInfiniteTransition(label = "rainbowShimmer")
        val shift by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 900f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "shift"
        )

        val rainbowColors = listOf(
            Color(0xFFFF1744),
            Color(0xFFFF9100),
            Color(0xFFFFEA00),
            Color(0xFF00E676),
            Color(0xFF00E5FF),
            Color(0xFF2979FF),
            Color(0xFFD500F9),
            Color(0xFFFF1744)
        )

        val shinyBrush = Brush.linearGradient(
            colors = rainbowColors,
            start = Offset(shift - 450f, 0f),
            end = Offset(shift + 450f, 80f)
        )

        val borderBrush = Brush.linearGradient(
            colors = listOf(
                Color(0xFF00E5FF),
                Color(0xFF00E676),
                Color(0xFFD500F9),
                Color(0xFFFF9100)
            ),
            start = Offset(shift - 300f, 0f),
            end = Offset(shift + 300f, 300f)
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFF05080D), Color(0xFF0B1220), Color(0xFF05080D))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 28.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(164.dp)
                        .clip(RoundedCornerShape(28.dp))
                        .border(3.dp, borderBrush, RoundedCornerShape(28.dp))
                        .background(Color(0xFF0A0F18))
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.splash_logo),
                        contentDescription = "DLMS Combo Logo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(22.dp))
                    )
                }

                Spacer(modifier = Modifier.height(28.dp))

                CircularProgressIndicator(
                    modifier = Modifier.size(44.dp),
                    color = Color(0xFF22F3C8),
                    trackColor = Color(0xFF1E293B),
                    strokeWidth = 4.dp
                )

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "Memuat DLMS... ${(progress * 100).toInt()}%",
                    color = Color(0xFFCBD5E1),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )

                Spacer(modifier = Modifier.height(8.dp))

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(6.dp)),
                    color = Color(0xFF22F3C8),
                    trackColor = Color(0xFF1E293B)
                )

                Spacer(modifier = Modifier.height(28.dp))

                Text(
                    text = "AFRIZAL SETUDIO",
                    style = TextStyle(
                        brush = shinyBrush,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 3.sp,
                        textAlign = TextAlign.Center
                    )
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = "PA 4.8 DSP  •  WISDOM DX-2060",
                    color = Color(0xFF64748B),
                    fontSize = 11.sp,
                    letterSpacing = 2.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    override fun onDestroy() {
        AudioCaptureService.onPcmFrame = null
        AudioCaptureService.onStateChanged = null
        super.onDestroy()
    }

    @Composable
    private fun TabButton(
        text: String,
        on: Boolean,
        activeColor: Color = Color(0xFF0EA47F),
        click: () -> Unit
    ) {
        Button(
            onClick = click,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (on) activeColor else Color(0xFF1B2230)
            )
        ) {
            Text(text, fontSize = 10.sp, maxLines = 1)
        }
    }

    private fun toggleOrientation() {
        landscape = !landscape
        requestedOrientation = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    private fun openYouTubeInternal(url: String) {
        runOnUiThread {
            val clean = url.trim().ifEmpty { if (desktop) DESKTOP_URL else MOBILE_URL }
            youtubeTab = true
            if (clean != currentYtUrl) {
                currentYtUrl = clean
                youtube.loadUrl(clean)
            }
        }
    }

    private fun setYouTubeModeInternal(isDesktop: Boolean) {
        runOnUiThread {
            if (desktop == isDesktop) return@runOnUiThread
            desktop = isDesktop
            youtube.settings.userAgentString = if (desktop) DESKTOP_UA else ""
            val target = if (desktop) DESKTOP_URL else MOBILE_URL
            currentYtUrl = target
            youtube.loadUrl(target)
        }
    }

    private fun applyYouTubeMuteState() {
        val m = if (ytMutedByDlms) "true" else "false"
        val js = "(function(){" +
            "window.__dlmsMute=" + m + ";" +
            "document.querySelectorAll('video,audio').forEach(function(el){el.muted=window.__dlmsMute;});" +
            "if(!window.__dlmsMuteTimer){" +
            "window.__dlmsMuteTimer=setInterval(function(){" +
            "document.querySelectorAll('video,audio').forEach(function(el){if(el.muted!==window.__dlmsMute)el.muted=window.__dlmsMute;});" +
            "},300);" +
            "}" +
            "})();"
        youtube.evaluateJavascript(js, null)
    }

    private fun toggleMode() {
        setYouTubeModeInternal(!desktop)
    }

    private fun syncYouTubeUrl(url: String) {
        currentYtUrl = url
        if (!dlmsReady) return
        val isVideo = url.contains("youtube.com/watch") ||
            url.contains("youtu.be/") ||
            url.contains("youtube.com/shorts/") ||
            url.contains("youtube.com/live/")
        if (isVideo) {
            val quoted = JSONObject.quote(url)
            dlms.post {
                dlms.evaluateJavascript(
                    "window.dlmsNativeBridge&&window.dlmsNativeBridge.onYouTubeUrl($quoted);",
                    null
                )
            }
        }
    }

    private fun requestAudioCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            notifyCaptureState(false, "Capture audio internal butuh Android 10+")
            return
        }
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            audioPermLauncher.launch(needed.toTypedArray())
        } else {
            launchMediaProjectionPrompt()
        }
    }

    private fun launchMediaProjectionPrompt() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        projectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun stopAudioCapture() {
        val svcIntent = Intent(this, AudioCaptureService::class.java).apply {
            action = AudioCaptureService.ACTION_STOP
        }
        startService(svcIntent)
    }

    private fun notifyCaptureState(active: Boolean, message: String) {
        audioBridgeOn = active
        if (!dlmsReady) return
        val quotedMsg = JSONObject.quote(message)
        dlms.post {
            dlms.evaluateJavascript(
                "window.dlmsNativeBridge&&window.dlmsNativeBridge.onCaptureState($active,$quotedMsg);",
                null
            )
        }
    }

    inner class DlmsBridge {
        @JavascriptInterface
        fun openYouTube(url: String?) {
            openYouTubeInternal(url ?: "")
        }

        @JavascriptInterface
        fun setYouTubeMode(isDesktop: Boolean) {
            setYouTubeModeInternal(isDesktop)
        }

        @JavascriptInterface
        fun toggleLandscape() {
            runOnUiThread { toggleOrientation() }
        }

        @JavascriptInterface
        fun startAudioCapture() {
            runOnUiThread { requestAudioCapture() }
        }

        @JavascriptInterface
        fun stopAudioCapture() {
            runOnUiThread { this@MainActivity.stopAudioCapture() }
        }

        @JavascriptInterface
        fun isCaptureSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        @JavascriptInterface
        fun isCapturing(): Boolean = AudioCaptureService.isRunning

        @JavascriptInterface
        fun getCurrentYouTubeUrl(): String = currentYtUrl

        @JavascriptInterface
        fun setYouTubeMuted(muted: Boolean) {
            runOnUiThread {
                ytMutedByDlms = muted
                applyYouTubeMuteState()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWebView() = WebView(this).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                filePicker.launch(params.createIntent())
                return true
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullView = view
                fullCallback = callback
            }

            override fun onHideCustomView() {
                fullView = null
                fullCallback = null
            }
        }
    }
}
