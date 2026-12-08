package cl.hauslink.hawidget.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import cl.hauslink.hawidget.R
import cl.hauslink.hawidget.data.AppSettings
import cl.hauslink.hawidget.data.HaApiClient
import cl.hauslink.hawidget.data.SettingsStore
import cl.hauslink.hawidget.worker.HaSyncWorker
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var settingsStore: SettingsStore
    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var settingsButton: ImageButton

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var currentSettings: AppSettings = AppSettings()
    private var activeLocalUrl: String = ""
    private var activeExternalUrl: String = ""
    private var fallbackAttempted: Boolean = false

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            HaSyncWorker.enqueueImmediateSync(applicationContext)
            loadConfiguredDashboard(openSettingsIfEmpty = false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsStore = SettingsStore(applicationContext)
        HaSyncWorker.schedulePeriodic(applicationContext)

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#E8E6E1"))
        }

        webView = createConfiguredWebView()
        settingsButton = createSettingsButton()

        rootContainer.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val buttonSizePx = dpToPx(44)
        val baseMarginPx = dpToPx(16)
        val buttonParams = FrameLayout.LayoutParams(buttonSizePx, buttonSizePx).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(baseMarginPx, baseMarginPx, baseMarginPx, baseMarginPx)
        }
        rootContainer.addView(settingsButton, buttonParams)

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val params = settingsButton.layoutParams as FrameLayout.LayoutParams
            params.setMargins(
                baseMarginPx + bars.left,
                baseMarginPx + bars.top,
                baseMarginPx + bars.right,
                baseMarginPx + bars.bottom,
            )
            settingsButton.layoutParams = params
            insets
        }

        setContentView(rootContainer)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    when {
                        customView != null -> hideCustomFullscreenView()
                        webView.canGoBack() -> webView.goBack()
                        else -> {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            },
        )

        if (savedInstanceState == null) {
            loadConfiguredDashboard(openSettingsIfEmpty = true)
        } else {
            webView.restoreState(savedInstanceState)
            lifecycleScope.launch {
                currentSettings = settingsStore.getSettings()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onPause() {
        webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        hideCustomFullscreenView()
        rootContainer.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }

    private fun openSettings() {
        settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
    }

    private fun loadConfiguredDashboard(openSettingsIfEmpty: Boolean) {
        lifecycleScope.launch {
            val settings = settingsStore.getSettings()
            currentSettings = settings
            if (!settings.hasDashboardUrl) {
                if (openSettingsIfEmpty) {
                    openSettings()
                }
                return@launch
            }

            activeLocalUrl = settings.dashboardLocalUrl.trim().trimEnd('/')
            activeExternalUrl = settings.dashboardExternalUrl.trim().trimEnd('/')
            fallbackAttempted = false

            val targetUrl = HaApiClient.resolveReachableUrl(
                localUrl = activeLocalUrl,
                externalUrl = activeExternalUrl,
            ) ?: return@launch

            if (targetUrl == activeExternalUrl) {
                fallbackAttempted = true
            }
            webView.loadUrl(targetUrl)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createConfiguredWebView(): WebView {
        return WebView(this).apply {
            val wv = this
            setBackgroundColor(Color.parseColor("#1C1C1A"))

            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(wv, true)
            }

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                useWideViewPort = true
                loadWithOverviewMode = true
                allowContentAccess = true
                javaScriptCanOpenWindowsAutomatically = false
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    return false
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError,
                ) {
                    super.onReceivedError(view, request, error)
                    if (!request.isForMainFrame) return

                    val failingUrl = request.url?.toString().orEmpty()
                    if (!fallbackAttempted &&
                        activeLocalUrl.isNotEmpty() &&
                        activeExternalUrl.isNotEmpty() &&
                        failingUrl.startsWith(activeLocalUrl)
                    ) {
                        fallbackAttempted = true
                        view.loadUrl(activeExternalUrl)
                    }
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                    if (view == null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    if (customView != null) {
                        callback?.onCustomViewHidden()
                        return
                    }
                    customView = view
                    customViewCallback = callback
                    webView.visibility = View.GONE
                    settingsButton.visibility = View.GONE
                    rootContainer.addView(
                        view,
                        FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        ),
                    )
                }

                override fun onHideCustomView() {
                    hideCustomFullscreenView()
                }
            }
        }
    }

    private fun hideCustomFullscreenView() {
        val view = customView ?: return
        rootContainer.removeView(view)
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        webView.visibility = View.VISIBLE
        settingsButton.visibility = View.VISIBLE
    }

    private fun createSettingsButton(): ImageButton {
        val background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(224, 28, 28, 26))
            setStroke(dpToPx(1), Color.argb(140, 244, 243, 239))
        }

        return ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dpToPx(10), dpToPx(10), dpToPx(10), dpToPx(10))
            this.background = background
            elevation = dpToPx(4).toFloat()
            contentDescription = "Ajustes"
            setOnClickListener { openSettings() }
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density + 0.5f).toInt()
    }
}
