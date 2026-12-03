package pl.lottoskaner

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var photoUri: Uri? = null

    private val takePicture =
        registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
            val uri = photoUri
            if (ok && uri != null) recognize(uri) else sendScan(JSONObject().put("ok", false).put("cancelled", true))
        }

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) recognize(uri) else sendScan(JSONObject().put("ok", false).put("cancelled", true))
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)

        val pageColor = ContextCompat.getColor(this, R.color.page)
        val stageColor = ContextCompat.getColor(this, R.color.stage)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageColor)
        }
        val topSpacer = View(this).apply { setBackgroundColor(stageColor) }
        web = WebView(this)
        val bottomSpacer = View(this).apply { setBackgroundColor(pageColor) }

        root.addView(topSpacer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottomSpacer, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topSpacer.layoutParams = (topSpacer.layoutParams as LinearLayout.LayoutParams).also { it.height = bars.top }
            bottomSpacer.layoutParams = (bottomSpacer.layoutParams as LinearLayout.LayoutParams).also {
                it.height = maxOf(bars.bottom, ime.bottom)
            }
            root.setPadding(bars.left, 0, bars.right, 0)
            topSpacer.requestLayout()
            bottomSpacer.requestLayout()
            WindowInsetsCompat.CONSUMED
        }

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setSupportZoom(false)
            mediaPlaybackRequiresUserGesture = true
        }
        web.setBackgroundColor(pageColor)
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (url.host == "appassets.androidplatform.net") return false
                openExternal(url)
                return true
            }
        }
        web.addJavascriptInterface(Bridge(), "AndroidBridge")
        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        if (web.url == null) web.loadUrl("https://appassets.androidplatform.net/assets/www/index.html")

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack() else finish()
            }
        })

    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.evaluateJavascript("window.onAppResume && window.onAppResume()", null)
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    // ---------------- Ticket scanning (ML Kit, on device) ----------------

    private fun recognize(uri: Uri) {
        val image = try {
            InputImage.fromFilePath(this, uri)
        } catch (e: Exception) {
            sendScan(JSONObject().put("ok", false).put("error", "image"))
            return
        }
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            .process(image)
            .addOnSuccessListener { text ->
                val lines = JSONArray()
                for (block in text.textBlocks) {
                    for (line in block.lines) {
                        val box = line.boundingBox
                        lines.put(
                            JSONObject()
                                .put("t", line.text)
                                .put("x", box?.left ?: 0)
                                .put("y", box?.centerY() ?: 0)
                                .put("h", box?.height() ?: 0)
                        )
                    }
                }
                sendScan(JSONObject().put("ok", true).put("lines", lines))
            }
            .addOnFailureListener { sendScan(JSONObject().put("ok", false).put("error", "ocr")) }
    }

    private fun sendScan(result: JSONObject) {
        runOnUiThread {
            web.evaluateJavascript("window.onNativeScan && window.onNativeScan($result)", null)
        }
    }

    private fun openExternal(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: ActivityNotFoundException) {
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun scan(source: String) {
            runOnUiThread {
                try {
                    if (source == "gallery") {
                        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    } else {
                        val dir = File(cacheDir, "scans").apply { mkdirs() }
                        val file = File(dir, "ticket.jpg")
                        val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                        photoUri = uri
                        takePicture.launch(uri)
                    }
                } catch (e: Exception) {
                    sendScan(JSONObject().put("ok", false).put("error", "launch"))
                }
            }
        }

        @JavascriptInterface
        fun openLink(url: String) {
            val uri = Uri.parse(url)
            if (uri.scheme == "https") runOnUiThread { openExternal(uri) }
        }
    }
}
