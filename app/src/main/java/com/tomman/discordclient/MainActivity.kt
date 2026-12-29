package com.tomman.discordclient

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val apiBase = "https://YOUR_KEY_SERVER_DOMAIN/api"
    private val discordUrl = "https://discord.com/app"
    private val maxTabs = 5
    private val webViews = arrayOfNulls<WebView>(maxTabs)
    private var activeTab = 0
    private var isOwner = false
    private val io = Executors.newSingleThreadExecutor()

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            webViews[activeTab]?.reload()
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        setupAudio()
        if (!hasMic()) micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)

        val keyInput = findViewById<EditText>(R.id.keyInput)
        val btnVerify = findViewById<Button>(R.id.btnVerifyKey)
        val btnOwnerPanel = findViewById<Button>(R.id.btnOwnerPanel)

        btnVerify.setOnClickListener {
            val key = keyInput.text.toString().trim()
            if (key.isEmpty()) return@setOnClickListener
            verifyKeyOnServer(key)
        }

        btnOwnerPanel.setOnClickListener { openOwnerKeyDialog() }

        setupTabButtons()
        setupVcButtons()
    }

    private fun verifyKeyOnServer(key: String) {
        io.execute {
            try {
                val conn = (URL("$apiBase/keys/verify").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                    outputStream.write("""{"key":"$key"}""".toByteArray())
                }
                val body = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(body)
                val valid = json.optBoolean("valid", false)
                val owner = json.optBoolean("isOwner", false)

                runOnUiThread {
                    if (!valid) {
                        Toast.makeText(this, "Invalid or expired key", Toast.LENGTH_SHORT).show()
                        return@runOnUiThread
                    }
                    isOwner = owner
                    findViewById<Button>(R.id.btnOwnerPanel).visibility =
                        if (isOwner) View.VISIBLE else View.GONE
                    findViewById<LinearLayout>(R.id.tabStrip).visibility = View.VISIBLE
                    findViewById<LinearLayout>(R.id.vcBar).visibility = View.VISIBLE
                    initTabs()
                    switchTab(0)
                }
            } catch (_: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Key server unreachable", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun openOwnerKeyDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 24, 32, 0)
        }
        val nameInput = EditText(this).apply { hint = "Custom Key Name" }
        val daysInput = EditText(this).apply {
            hint = "Days (e.g. 7, 30)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val deleteInput = EditText(this).apply { hint = "Key to Delete (optional)" }
        container.addView(nameInput)
        container.addView(daysInput)
        container.addView(deleteInput)

        AlertDialog.Builder(this)
            .setTitle("Owner Key Manager")
            .setView(container)
            .setPositiveButton("Create Key") { _, _ ->
                val name = nameInput.text.toString().trim()
                val days = daysInput.text.toString().toIntOrNull() ?: 1
                ownerKeyAction("create", name, days, null)
            }
            .setNegativeButton("Delete Key") { _, _ ->
                val target = deleteInput.text.toString().trim()
                if (target.isNotEmpty()) ownerKeyAction("delete", null, null, target)
            }
            .show()
    }

    private fun ownerKeyAction(action: String, name: String?, days: Int?, targetKey: String?) {
        io.execute {
            try {
                val payload = JSONObject().apply {
                    put("action", action)
                    if (name != null) put("name", name)
                    if (days != null) put("days", days)
                    if (targetKey != null) put("targetKey", targetKey)
                }
                val conn = (URL("$apiBase/owner/keys").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                    outputStream.write(payload.toString().toByteArray())
                }
                val msg = JSONObject(conn.inputStream.bufferedReader().readText()).optString("message", "Done")
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
            } catch (_: Exception) {
                runOnUiThread { Toast.makeText(this, "Owner API error", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initTabs() {
        val holder = findViewById<FrameLayout>(R.id.webContainer)
        val bwMatrix = ColorMatrix().apply { setSaturation(0f) }
        val bwPaint = Paint().apply { colorFilter = ColorMatrixColorFilter(bwMatrix) }

        for (i in 0 until maxTabs) {
            if (webViews[i] != null) continue
            val wv = WebView(this).apply {
                visibility = View.GONE
                setLayerType(View.LAYER_TYPE_HARDWARE, bwPaint)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.setSupportMultipleWindows(false)
                settings.userAgentString =
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val host = request?.url?.host ?: return true
                        return !(host == "discord.com" || host.endsWith(".discord.com"))
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        applyBlackAndWhiteDiscordCss(view)
                    }
                }

                webChromeClient = object : WebChromeClient() {
                    override fun onPermissionRequest(request: PermissionRequest?) {
                        request ?: return
                        val audioOnly = request.resources.filter {
                            it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                        }.toTypedArray()
                        if (audioOnly.isNotEmpty() && hasMic()) request.grant(audioOnly) else request.deny()
                    }
                }
                loadUrl(discordUrl)
            }
            webViews[i] = wv
            holder.addView(wv)
        }
    }

    private fun setupTabButtons() {
        val ids = listOf(R.id.tab1, R.id.tab2, R.id.tab3, R.id.tab4, R.id.tab5)
        ids.forEachIndexed { idx, id ->
            findViewById<Button>(id).setOnClickListener { switchTab(idx) }
        }
    }

    private fun switchTab(index: Int) {
        activeTab = index.coerceIn(0, maxTabs - 1)
        for (i in 0 until maxTabs) {
            webViews[i]?.visibility = if (i == activeTab) View.VISIBLE else View.GONE
        }
    }

    private fun setupVcButtons() {
        findViewById<Button>(R.id.btnJoinAllVc).setOnClickListener {
            val js = """
                document.querySelector('[aria-label*="Voice"], [aria-label*="Connect"]')?.click();
            """.trimIndent()
            webViews.forEach { it?.evaluateJavascript(js, null) }
        }

        findViewById<Button>(R.id.btnToggleMicAll).setOnClickListener {
            val js = """
                document.querySelector('[aria-label*="Mute"]')?.click();
            """.trimIndent()
            webViews.forEach { it?.evaluateJavascript(js, null) }
        }

        findViewById<Button>(R.id.btnInjectVoice).setOnClickListener {
            val js = """
                if (window.__TOMMAN_VOICE_MIX__) window.__TOMMAN_VOICE_MIX__();
            """.trimIndent()
            webViews.forEach { it?.evaluateJavascript(js, null) }
        }
    }

    private fun applyBlackAndWhiteDiscordCss(view: WebView?) {
        val cssJs = """
            (function(){
                if (document.getElementById('tomman-bw')) return;
                const s = document.createElement('style');
                s.id = 'tomman-bw';
                s.textContent = 'html, body, #app-mount { filter: grayscale(100%) contrast(115%) !important; background: #000 !important; color: #fff !important; }';
                document.head.appendChild(s);
            })();
        """.trimIndent()
        view?.evaluateJavascript(cssJs, null)
    }

    private fun hasMic(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun setupAudio() {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        am.isSpeakerphoneOn = true
    }
}
