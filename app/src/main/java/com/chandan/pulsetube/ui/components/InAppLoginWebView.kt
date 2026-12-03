package com.chandan.pulsetube.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.chandan.pulsetube.core.model.MediaPlatform
import com.chandan.pulsetube.ui.theme.PulseColors
import kotlinx.coroutines.delay

/**
 * Controlled in-app WebView for Instagram / YouTube / X login.
 *
 * Key Android protections:
 * 1. App-Link Lock: blocks intent://, instagram://, vnd.youtube://, twitter://, market:// redirects
 *    and forces all http(s) navigation inside this WebView so installed IG/YT APKs NEVER hijack login.
 * 2. Google UA Fix: strips "; wv" from WebView User-Agent so Google Sign-In permits authentication.
 * 3. Automatic Cookie Capture: polls CookieManager for session tokens and saves strictly on-device.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InAppLoginWebView(
    platform: MediaPlatform,
    initialUrl: String,
    tryCaptureCookies: () -> Boolean,
    onCompleted: (captured: Boolean) -> Unit,
    onCancel: () -> Unit
) {
    var pageLoading by remember { mutableStateOf(true) }
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var capturedDone by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onCancel()
        }
    }

    // Periodic check so login completes automatically right after 2FA / redirect settles
    LaunchedEffect(platform) {
        while (!capturedDone) {
            delay(1500L)
            if (tryCaptureCookies()) {
                capturedDone = true
                onCompleted(true)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PulseColors.Surface)
            .statusBarsPadding()
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = PulseColors.SurfaceLow
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    IconButton(onClick = onCancel) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close",
                            tint = PulseColors.OnSurface
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = PulseColors.Success,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Column {
                        Text(
                            text = "${platform.displayName} On-Device Sign In",
                            color = PulseColors.OnSurface,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Locked inside PulseTube • Never leaves phone",
                            color = PulseColors.OnSurfaceVariant,
                            fontSize = 10.sp
                        )
                    }
                }

                Button(
                    onClick = {
                        val ok = tryCaptureCookies()
                        onCompleted(ok)
                    },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = PulseColors.Primary),
                    modifier = Modifier.height(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Save", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (pageLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = PulseColors.Secondary,
                trackColor = PulseColors.SurfaceHigh
            )
        }

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        cacheMode = WebSettings.LOAD_DEFAULT
                        // Critical: strip "; wv" so Google / YouTube login works without disallowed_useragent
                        val defaultUa = userAgentString ?: ""
                        userAgentString = defaultUa
                            .replace("; wv", "")
                            .replace("Version/4.0 ", "")
                    }

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val uri = request?.url ?: return false
                            val scheme = uri.scheme?.lowercase().orEmpty()
                            // Force ALL http/https inside this WebView; block native app intents (instagram://, intent://, etc.)
                            return scheme != "http" && scheme != "https"
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            pageLoading = true
                            if (url != null) currentUrl = url
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            pageLoading = false
                            if (url != null) currentUrl = url
                            if (!capturedDone && tryCaptureCookies()) {
                                capturedDone = true
                                onCompleted(true)
                            }
                        }
                    }

                    loadUrl(initialUrl)
                    webViewRef = this
                }
            }
        )
    }
}
