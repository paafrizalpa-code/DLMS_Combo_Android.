package com.afrizalaudio.rack

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    // tombol PILIH MP3 / MP4
    private var pick: ValueCallback<Array<Uri>>? = null
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        pick?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        pick = null
    }

    private fun hideSystemBars() {
        // status bar HP (jam, sinyal, notif) didelikne
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemBars()
        setContent {
            var showSplash by remember { mutableStateOf(true) }
            var splashProgress by remember { mutableFloatStateOf(0f) }
            var showYouTube by remember { mutableStateOf(false) }
            var ytInitialized by remember { mutableStateOf(false) }
            var ytDesktopMode by remember { mutableStateOf(false) }
            var ytWebViewRef by remember { mutableStateOf<WebView?>(null) }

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

            BackHandler(enabled = showSplash || showYouTube) {
                if (showSplash) return@BackHandler
                val wv = ytWebViewRef
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                } else {
                    // Sembunyikan YouTube ke latar belakang -> SUARA TETAP JALAN!
                    showYouTube = false
                }
            }

            Box(modifier = Modifier.fillMaxSize().background(Color(0xFF06080C))) {
                // LAYER 1: Rack / Mixer utama (index.html)
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (showYouTube) 0f else 2f),
                    factory = { context ->
                        WebView(context).apply {
                            overScrollMode = View.OVER_SCROLL_NEVER
                            webViewClient = WebViewClient()
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                mediaPlaybackRequiresUserGesture = false
                                allowFileAccess = true
                                cacheMode = WebSettings.LOAD_DEFAULT
                            }
                            addJavascriptInterface(
                                YouTubeBridge(
                                    onOpenYouTube = { _, mode ->
                                        post {
                                            ytDesktopMode = (mode == "desktop")
                                            ytInitialized = true
                                            showYouTube = true
                                        }
                                    },
                                    onSetGain = { gain ->
                                        val v = gain.coerceIn(0.0, 1.0)
                                        RackLink.mainHandler.post {
                                            RackLink.yt?.evaluateJavascript(
                                                "window.__dlmsTap&&window.__dlmsTap.setVolume($v)",
                                                null
                                            )
                                        }
                                    },
                                    onSetDsp = { json ->
                                        RackLink.mainHandler.post {
                                            RackLink.yt?.evaluateJavascript(
                                                "window.__dlmsTap&&window.__dlmsTap.setDsp($json)",
                                                null
                                            )
                                        }
                                    }
                                ),
                                "AndroidYouTubeBridge"
                            )
                            webChromeClient = object : WebChromeClient() {
                                override fun onShowFileChooser(v: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                                    pick?.onReceiveValue(null)
                                    pick = cb
                                    return try { picker.launch(p.createIntent()); true } catch (e: Exception) { pick = null; false }
                                }
                            }
                            RackLink.rack = this
                            loadUrl("file:///android_asset/index.html")
                        }
                    }
                )

                // LAYER 2: YouTube Resmi (AndroidWebView) -> TIDAK DI-DESTROY saat tekan X!
                if (ytInitialized) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(if (showYouTube) 3f else -1f)
                            .alpha(if (showYouTube) 1f else 0f)
                            .background(Color(0xFF06080C))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF0B1420))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (ytDesktopMode) "YouTube Desktop • CH 1/2" else "YouTube Mobile • CH 1/2",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(
                                    onClick = { ytDesktopMode = !ytDesktopMode },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(if (ytDesktopMode) "Mobile" else "Desktop", fontSize = 11.sp)
                                }
                                Button(
                                    onClick = { showYouTube = false },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE11D48)),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text("✕", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                                }
                            }
                        }
                        OfficialYouTubeWebView(
                            desktopMode = ytDesktopMode,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            onWebViewReady = { ytWebViewRef = it; RackLink.yt = it }
                        )
                    }
                }

                // LAYER 3: Splash Screen 10 detik AFRIZAL SETUDIO (landscape-friendly)
                if (showSplash) {
                    Box(modifier = Modifier.fillMaxSize().zIndex(10f)) {
                        SplashOverlay(progress = splashProgress)
                    }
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                modifier = Modifier.padding(horizontal = 32.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(148.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .border(3.dp, borderBrush, RoundedCornerShape(24.dp))
                        .background(Color(0xFF0A0F18))
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.splash_logo),
                        contentDescription = "Sound System Rack Logo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(18.dp))
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "AFRIZAL SETUDIO",
                        style = TextStyle(
                            brush = shinyBrush,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 3.sp,
                            textAlign = TextAlign.Center
                        )
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "SOUND SYSTEM RACK  •  MIXER CONSOLE",
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        letterSpacing = 2.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    CircularProgressIndicator(
                        modifier = Modifier.size(36.dp),
                        color = Color(0xFF22F3C8),
                        trackColor = Color(0xFF1E293B),
                        strokeWidth = 3.5.dp
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "Memuat Rack... ${(progress * 100).toInt()}%",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .width(240.dp)
                            .height(6.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        color = Color(0xFF22F3C8),
                        trackColor = Color(0xFF1E293B)
                    )
                }
            }
        }
    }
}
