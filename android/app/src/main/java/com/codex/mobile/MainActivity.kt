package com.codex.mobile

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "CodexMainActivity"
        private const val STORAGE_PERMISSION_REQUEST = 4101
    }

    private lateinit var webView: WebView
    private lateinit var loadingOverlay: View
    private lateinit var statusText: TextView
    private lateinit var statusDetail: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var serverManager: CodexServerManager
    private var browserLoginPending = false
    private var authCheckInFlight = false
    private var setupStarted = false
    private var providerMode = "chatgpt"
    private var startupApiKey: String? = null
    private var startupOllama: CodexServerManager.OllamaConfig? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        loadingOverlay = findViewById(R.id.loadingOverlay)
        statusText = findViewById(R.id.statusText)
        statusDetail = findViewById(R.id.statusDetail)
        progressBar = findViewById(R.id.progressBar)

        serverManager = CodexServerManager(this)

        requestBatteryOptimizationExemption()
        startForegroundService()
        setupWebView()
        requestPersistentCachePermission()
    }

    private fun requestPersistentCachePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
                STORAGE_PERMISSION_REQUEST,
            )
        } else {
            showProviderSelection()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == STORAGE_PERMISSION_REQUEST) {
            // The cache is an optimization, not a setup prerequisite. Continue
            // even if the user declines shared-storage access.
            showProviderSelection()
        }
    }

    private fun showProviderSelection() {
        if (setupStarted) return
        val choices = arrayOf("ChatGPT browser login", "OpenAI API key", "Ollama Cloud")
        var selected = 0
        AlertDialog.Builder(this)
            .setTitle("Choose your agent provider")
            .setSingleChoiceItems(choices, 0) { _, which -> selected = which }
            .setMessage("You can change providers later by reopening setup.")
            .setPositiveButton("Continue") { _, _ ->
                when (selected) {
                    1 -> {
                        Thread {
                            val key = requestApiKey()
                            runOnUiThread {
                                if (key.isBlank()) showError("No OpenAI API key was provided") else {
                                    providerMode = "openai_key"
                                    startupApiKey = key
                                    startSetupFlowOnce()
                                }
                            }
                        }.start()
                    }
                    2 -> {
                        Thread {
                            val config = requestOllamaConfig()
                            runOnUiThread {
                                if (config == null) showError("Ollama requires an API key and model") else {
                                    providerMode = "ollama"
                                    startupOllama = config
                                    startSetupFlowOnce()
                                }
                            }
                        }.start()
                    }
                    else -> {
                        providerMode = "chatgpt"
                        startSetupFlowOnce()
                    }
                }
            }
            .setCancelable(false)
            .show()
    }

    private fun startSetupFlowOnce() {
        if (setupStarted) return
        setupStarted = true
        startSetupFlow()
    }

    override fun onResume() {
        super.onResume()
        if (!browserLoginPending || authCheckInFlight) return

        // Codex consumes the OAuth redirect through its loopback listener. On
        // Android the user may return here before that listener exits, so check
        // the saved token and release a stale waiter when authentication exists.
        authCheckInFlight = true
        Thread {
            val loggedIn = try {
                serverManager.isLoggedIn()
            } catch (e: Exception) {
                Log.w(TAG, "Authentication status check failed: ${e.message}")
                false
            }
            if (loggedIn) {
                serverManager.stopLoginWaiter()
                runOnUiThread {
                    browserLoginPending = false
                    updateStatus("Authentication detected", "Continuing setup…")
                }
            }
            authCheckInFlight = false
        }.start()
    }

    override fun onDestroy() {
        super.onDestroy()
        serverManager.stopLoginWaiter()
        serverManager.stopServer()
        stopService(Intent(this, CodexForegroundService::class.java))
    }

    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) return

        try {
            @Suppress("BatteryLife")
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not request battery optimization exemption: ${e.message}")
        }
    }

    private fun startForegroundService() {
        val intent = Intent(this, CodexForegroundService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    @Deprecated("Use onBackPressedDispatcher")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            setSupportZoom(false)
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                url: String,
            ): Boolean = false
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                Log.d(TAG, "[WebView] ${msg.sourceId()}:${msg.lineNumber()} ${msg.message()}")
                return true
            }
        }
    }

    private fun startSetupFlow() {
        showLoading(true)
        setStatus("Initializing…")

        Thread {
            try {
                runSetup()
            } catch (e: Exception) {
                Log.e(TAG, "Setup failed", e)
                runOnUiThread {
                    showError(e.message ?: "Unknown error")
                }
            }
        }.start()
    }

    private fun runSetup() {
        // Step 1: Extract bootstrap
        if (!BootstrapInstaller.isBootstrapInstalled(this)) {
            updateStatus("Extracting environment…")
            BootstrapInstaller.install(this) { msg -> updateStatus(msg) }
        }
        updateStatus("Environment ready")

        // Step 1b: Install proot (needed for dpkg/apt-get path remapping)
        if (!serverManager.isProotInstalled()) {
            updateStatus("Installing proot…", "Needed for package management")
            val prootOk = serverManager.installProot { msg -> updateDetail(msg) }
            if (!prootOk) {
                throw RuntimeException("Failed to install proot")
            }
        }
        updateStatus("proot ready")

        // Step 2: Install Node.js
        if (!serverManager.isNodeInstalled()) {
            updateStatus("Installing Node.js (first run)…", "This may take a few minutes")
            val nodeOk = serverManager.installNode { msg -> updateDetail(msg) }
            if (!nodeOk) {
                throw RuntimeException("Failed to install Node.js")
            }
        }
        updateStatus("Node.js ready")

        // Step 2b: Install Python
        if (!serverManager.isPythonInstalled()) {
            updateStatus("Installing Python…")
            val pyOk = serverManager.installPython { msg -> updateDetail(msg) }
            if (!pyOk) {
                Log.w(TAG, "Python install failed — continuing without it")
            }
        }

        // Step 2c: Install bionic-compat.js (Android platform shim for Node.js)
        serverManager.ensureBionicCompat()

        // Step 2d: Install OpenClaw
        if (!serverManager.isOpenClawInstalled()) {
            updateStatus("Installing build dependencies…")
            serverManager.installOpenClawDeps { msg -> updateDetail(msg) }

            updateStatus("Installing OpenClaw…", "This may take several minutes")
            val openclawOk = serverManager.installOpenClaw { msg -> updateDetail(msg) }
            if (!openclawOk) {
                Log.w(TAG, "OpenClaw install failed — continuing without it")
            } else {
                updateStatus("OpenClaw installed")
            }
        }

        // Step 3: Install Codex CLI
        if (!serverManager.isCodexInstalled()) {
            updateStatus("Installing Codex CLI…", "This may take a few minutes")
            val codexOk = serverManager.installCodex { msg -> updateDetail(msg) }
            if (!codexOk) {
                throw RuntimeException(
                    listOf("Failed to install Codex", serverManager.lastErrorDetails)
                        .filterNotNull()
                        .joinToString("\n\n"),
                )
            }
        }

        // Ensure codex wrapper script exists
        serverManager.ensureCodexWrapperScript()

        // Step 3a: Extract web UI from APK assets (every launch)
        updateStatus("Updating web UI…")
        serverManager.installServerBundle { msg -> updateDetail(msg) }

        // Step 3b: Install native platform binary
        if (!serverManager.isPlatformBinaryInstalled()) {
            updateStatus("Installing Codex platform binary…")
            val binOk = serverManager.installPlatformBinary { msg -> updateDetail(msg) }
            if (!binOk) {
                throw RuntimeException("Failed to install Codex platform binary")
            }
        }
        updateStatus("Codex ready")

        // Cache dependencies before authentication so a login problem never
        // forces the user to redownload the entire environment on reinstall.
        updateStatus("Saving dependency cache…")
        BootstrapInstaller.savePersistentDependencyCache(this)

        // Step 3c: Write full-access config and create default workspace
        serverManager.ensureFullAccessConfig()
        serverManager.ensureDefaultWorkspace()

        // Step 4: Start CONNECT proxy (needed for native binary DNS/TLS)
        updateStatus("Starting network proxy…")
        if (!serverManager.startProxy()) {
            throw RuntimeException("Failed to start network proxy")
        }

        // Step 5: Authenticate via `codex login`
        updateStatus("Checking authentication…")
        if (providerMode == "ollama") {
            updateStatus("Using Ollama Cloud", "ChatGPT login is not required")
        } else if (providerMode == "openai_key" && !startupApiKey.isNullOrBlank()) {
            updateStatus("Authenticating with OpenAI API key…")
            if (!serverManager.loginWithApiKey(startupApiKey!!)) {
                throw RuntimeException("OpenAI API key login failed")
            }
        } else if (!serverManager.isLoggedIn()) {
            updateStatus("Login required — opening browser…")
            browserLoginPending = true
            val authOk = serverManager.loginWithUrl(
                onLoginUrl = { url ->
                    runOnUiThread {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    }
                },
                onProgress = { msg -> updateDetail(msg) },
            )
            if (!authOk && !serverManager.isLoggedIn()) {
                updateStatus("Browser login failed — enter API key manually")
                val apiKey = requestApiKey()
                if (apiKey.isBlank()) {
                    throw RuntimeException("No API key provided")
                }
                val loginOk = serverManager.loginWithApiKey(apiKey)
                if (!loginOk) {
                    throw RuntimeException("Login failed — check your API key")
                }
            }
            browserLoginPending = false
        }
        updateStatus(if (providerMode == "ollama") "Ollama selected" else "Authenticated")

        // Step 6: Health check
        if (providerMode != "ollama") {
            updateStatus("Verifying API access…", "Checking available models")
            val healthOk = serverManager.healthCheck { msg -> updateDetail(msg) }
            if (!healthOk) {
                throw RuntimeException("API health check failed — no accessible Codex model was found")
            }
            updateStatus("API verified")
        }

        // Step 7: Configure and start OpenClaw
        if (serverManager.isOpenClawInstalled()) {
            updateStatus("Configuring OpenClaw…")
            val ollama = if (startupOllama != null) {
                startupOllama
            } else if (serverManager.hasOllamaConfig()) {
                null
            } else {
                requestOllamaConfig()
            }
            serverManager.configureOpenClawAuth(ollama)

            updateStatus("Starting OpenClaw gateway…")
            serverManager.startOpenClawGateway()

            updateStatus("Starting OpenClaw Control UI…")
            serverManager.startOpenClawControlUiServer()
        }

        // Step 8: Start web server
        updateStatus("Starting server…")
        val started = serverManager.startServer()
        if (!started) {
            throw RuntimeException("Failed to start server")
        }

        // Step 9: Wait for ready
        updateStatus("Waiting for server…")
        val ready = serverManager.waitForServer(timeoutMs = 90_000)
        if (!ready) {
            throw RuntimeException("Server did not start in time")
        }

        // Step 10: Show web UI
        runOnUiThread {
            showLoading(false)
            webView.visibility = View.VISIBLE
            webView.loadUrl("http://127.0.0.1:${CodexServerManager.SERVER_PORT}/")
        }
    }

    /**
     * Fallback: prompt for API key if browser login fails.
     */
    private fun requestApiKey(): String {
        var result = ""
        val lock = Object()

        runOnUiThread {
            val input = EditText(this).apply {
                hint = getString(R.string.api_key_hint)
                setSingleLine(true)
            }
            val padding = (24 * resources.displayMetrics.density).toInt()
            val container = android.widget.FrameLayout(this).apply {
                setPadding(padding, padding / 2, padding, 0)
                addView(input)
            }

            AlertDialog.Builder(this)
                .setTitle(R.string.api_key_title)
                .setMessage(R.string.api_key_message)
                .setView(container)
                .setCancelable(false)
                .setPositiveButton(R.string.ok) { _, _ ->
                    result = input.text.toString().trim()
                    synchronized(lock) { lock.notifyAll() }
                }
                .setNegativeButton(R.string.cancel) { _, _ ->
                    synchronized(lock) { lock.notifyAll() }
                }
                .show()
        }

        synchronized(lock) {
            lock.wait(300_000)
        }
        return result
    }

    private fun requestOllamaConfig(): CodexServerManager.OllamaConfig? {
        var result: CodexServerManager.OllamaConfig? = null
        val lock = Object()
        runOnUiThread {
            val container = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                val padding = (24 * resources.displayMetrics.density).toInt()
                setPadding(padding, padding / 2, padding, 0)
            }
            val key = EditText(this).apply {
                hint = "Ollama API key (optional)"
                setSingleLine(true)
            }
            val model = EditText(this).apply {
                hint = "Model, e.g. kimi-k2.5:cloud"
                setSingleLine(true)
            }
            container.addView(key)
            container.addView(model)
            AlertDialog.Builder(this)
                .setTitle("Optional Ollama agent")
                .setMessage("Add an Ollama Cloud model now, or cancel to keep Codex as the agent.")
                .setView(container)
                .setPositiveButton("Use Ollama") { _, _ ->
                    val apiKey = key.text.toString().trim()
                    val modelId = model.text.toString().trim()
                    if (apiKey.isNotBlank() && modelId.isNotBlank()) {
                        result = CodexServerManager.OllamaConfig(apiKey, modelId)
                    }
                    synchronized(lock) { lock.notifyAll() }
                }
                .setNegativeButton("Keep Codex") { _, _ ->
                    synchronized(lock) { lock.notifyAll() }
                }
                .setCancelable(false)
                .show()
        }
        synchronized(lock) { lock.wait(300_000) }
        return result
    }

    // ── UI helpers ──────────────────────────────────────────────────────────

    private fun showError(message: String) {
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.error_title)
            .setMessage(message)
            .setPositiveButton(R.string.retry) { _, _ ->
                startSetupFlow()
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                finish()
            }
            .setCancelable(false)
            .create()
        dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "Copy details") { _, _ ->
            val clipboard = getSystemService(android.content.ClipboardManager::class.java)
            clipboard.setPrimaryClip(
                android.content.ClipData.newPlainText("Mobile Dev Station error", message),
            )
        }
        dialog.show()
    }

    private fun showLoading(show: Boolean) {
        loadingOverlay.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun setStatus(text: String, detail: String? = null) {
        statusText.text = text
        if (detail != null) {
            statusDetail.text = detail
            statusDetail.visibility = View.VISIBLE
        } else {
            statusDetail.visibility = View.GONE
        }
    }

    private fun updateStatus(text: String, detail: String? = null) {
        runOnUiThread { setStatus(text, detail) }
    }

    private fun updateDetail(text: String) {
        runOnUiThread {
            statusDetail.text = text
            statusDetail.visibility = View.VISIBLE
        }
    }
}
