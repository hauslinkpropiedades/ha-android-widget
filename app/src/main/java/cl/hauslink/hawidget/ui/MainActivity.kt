package cl.hauslink.hawidget.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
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
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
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
import cl.hauslink.hawidget.data.UpdateCheckResult
import cl.hauslink.hawidget.data.UpdateManager
import cl.hauslink.hawidget.data.UpdateReleaseInfo
import cl.hauslink.hawidget.realtime.HaRealtimeService
import cl.hauslink.hawidget.worker.HaSyncWorker
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var settingsStore: SettingsStore
    private lateinit var rootContainer: FrameLayout
    private lateinit var webView: WebView
    private lateinit var settingsButton: ImageButton

    private lateinit var otaBannerContainer: LinearLayout
    private lateinit var otaBannerLabel: TextView
    private lateinit var otaBannerAction: Button
    private lateinit var otaBannerClose: TextView
    private lateinit var otaBannerProgress: ProgressBar

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var currentSettings: AppSettings = AppSettings()
    private var activeLocalUrl: String = ""
    private var activeExternalUrl: String = ""
    private var fallbackAttempted: Boolean = false

    private var availableRelease: UpdateReleaseInfo? = null
    private var pendingInstallApk: File? = null
    private var isDownloadingOta: Boolean = false

    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            loadConfiguredDashboard(openSettingsIfEmpty = false)
        }
    }

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apkFile = pendingInstallApk
        if (apkFile != null && apkFile.exists() && UpdateManager.canInstallPackages(this)) {
            pendingInstallApk = null
            UpdateManager.launchApkInstaller(this, apkFile)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsStore = SettingsStore(applicationContext)
        HaSyncWorker.schedulePeriodic(this)
        HaRealtimeService.startIfUnlocked(this, forceSync = false)

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#E8E6E1"))
        }

        webView = createConfiguredWebView()
        settingsButton = createSettingsButton()
        otaBannerContainer = createOtaBanner()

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

        val bannerMarginPx = dpToPx(12)
        val bannerParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            gravity = Gravity.TOP
            setMargins(bannerMarginPx, bannerMarginPx, bannerMarginPx, 0)
        }
        rootContainer.addView(otaBannerContainer, bannerParams)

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

            val otaParams = otaBannerContainer.layoutParams as FrameLayout.LayoutParams
            otaParams.setMargins(
                bannerMarginPx + bars.left,
                bannerMarginPx + bars.top,
                bannerMarginPx + bars.right,
                0,
            )
            otaBannerContainer.layoutParams = otaParams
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

        checkOtaSilently()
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

    private fun checkOtaSilently() {
        lifecycleScope.launch {
            currentSettings = settingsStore.getSettings()
            UpdateManager.checkForUpdate().onSuccess { result ->
                if (result is UpdateCheckResult.UpdateAvailable) {
                    availableRelease = result.release
                    otaBannerLabel.text = "Nueva versión v${result.release.versionName}"
                    otaBannerAction.text = "Descargar e instalar"
                    otaBannerAction.isEnabled = true
                    otaBannerProgress.visibility = View.GONE
                    otaBannerContainer.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun downloadAndInstallOta(release: UpdateReleaseInfo) {
        if (isDownloadingOta) return
        isDownloadingOta = true
        otaBannerAction.isEnabled = false
        otaBannerAction.text = "0%"
        otaBannerLabel.text = "Descargando v${release.versionName}..."
        otaBannerProgress.isIndeterminate = false
        otaBannerProgress.progress = 0
        otaBannerProgress.visibility = View.VISIBLE

        lifecycleScope.launch {
            val result = UpdateManager.downloadApk(
                context = applicationContext,
                release = release,
                onProgress = { pct ->
                    if (pct >= 0) {
                        otaBannerProgress.isIndeterminate = false
                        otaBannerProgress.progress = pct
                        otaBannerAction.text = "$pct%"
                    } else {
                        otaBannerProgress.isIndeterminate = true
                        otaBannerAction.text = "..."
                    }
                },
            )
            isDownloadingOta = false
            otaBannerProgress.visibility = View.GONE
            result.fold(
                onSuccess = { apkFile ->
                    if (UpdateManager.canInstallPackages(this@MainActivity)) {
                        otaBannerLabel.text = "Instalando v${release.versionName}..."
                        otaBannerAction.text = "Instalar"
                        otaBannerAction.isEnabled = true
                        UpdateManager.launchApkInstaller(this@MainActivity, apkFile)
                    } else {
                        pendingInstallApk = apkFile
                        otaBannerLabel.text = "Permite instalar apps desconocidas"
                        otaBannerAction.text = "Instalar"
                        otaBannerAction.isEnabled = true
                        unknownSourcesLauncher.launch(
                            UpdateManager.createUnknownSourcesIntent(this@MainActivity)
                        )
                    }
                },
                onFailure = { error ->
                    otaBannerLabel.text = error.message ?: "Error al descargar"
                    otaBannerAction.text = "Reintentar"
                    otaBannerAction.isEnabled = true
                },
            )
        }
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
                    otaBannerContainer.visibility = View.GONE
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

    private fun createOtaBanner(): LinearLayout {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(12).toFloat()
            setColor(Color.parseColor("#F4F3EF"))
            setStroke(dpToPx(1), Color.parseColor("#C8C4BC"))
        }

        val actionBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpToPx(8).toFloat()
            setColor(Color.parseColor("#EA580C"))
        }

        otaBannerLabel = TextView(this).apply {
            setTextColor(Color.parseColor("#1C1C1A"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }

        otaBannerAction = Button(this).apply {
            text = "Descargar e instalar"
            setTextColor(Color.WHITE)
            textSize = 12f
            isAllCaps = false
            background = actionBg
            setPadding(dpToPx(12), dpToPx(6), dpToPx(12), dpToPx(6))
            minHeight = 0
            minimumHeight = 0
            setOnClickListener {
                val apk = pendingInstallApk
                if (apk != null && apk.exists() && UpdateManager.canInstallPackages(this@MainActivity)) {
                    pendingInstallApk = null
                    UpdateManager.launchApkInstaller(this@MainActivity, apk)
                    return@setOnClickListener
                }
                availableRelease?.let { release ->
                    downloadAndInstallOta(release)
                }
            }
        }

        otaBannerClose = TextView(this).apply {
            text = "×"
            setTextColor(Color.parseColor("#6E6D68"))
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dpToPx(10), dpToPx(2), dpToPx(4), dpToPx(2))
            setOnClickListener {
                otaBannerContainer.visibility = View.GONE
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(otaBannerLabel)
            addView(otaBannerAction)
            addView(otaBannerClose)
        }

        otaBannerProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(6),
            ).apply {
                topMargin = dpToPx(8)
            }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            elevation = dpToPx(6).toFloat()
            setPadding(dpToPx(12), dpToPx(10), dpToPx(10), dpToPx(10))
            visibility = View.GONE
            addView(topRow)
            addView(otaBannerProgress)
        }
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
