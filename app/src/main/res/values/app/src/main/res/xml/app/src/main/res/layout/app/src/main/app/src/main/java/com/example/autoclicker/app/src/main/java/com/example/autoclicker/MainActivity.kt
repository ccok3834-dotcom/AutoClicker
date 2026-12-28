package com.example.autoclicker

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var etUrl: EditText
    private lateinit var webView: WebView
    private lateinit var rbWebMode: RadioButton
    private lateinit var etScriptBox: EditText
    private lateinit var btnPlusTarget: Button
    private lateinit var lvApps: ListView

    private data class AppItem(val name: String, val packageName: String)
    private val appList = mutableListOf<AppItem>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        etUrl = findViewById(R.id.etUrl)
        webView = findViewById(R.id.webView)
        rbWebMode = findViewById(R.id.rbWebMode)
        etScriptBox = findViewById(R.id.etScriptBox)
        btnPlusTarget = findViewById(R.id.btnPlusTarget)
        lvApps = findViewById(R.id.lvApps)

        val btnGoUrl = findViewById<Button>(R.id.btnGoUrl)
        val btnEnable = findViewById<Button>(R.id.btnEnableAccessibility)
        val btnBackAction = findViewById<Button>(R.id.btnBackAction)
        val btnRunScript = findViewById<Button>(R.id.btnRunScript)
        val btnStopScript = findViewById<Button>(R.id.btnStopScript)

        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.loadUrl("https://www.tiktok.com")

        btnGoUrl.setOnClickListener {
            var url = etUrl.text.toString().trim()
            if (url.isNotEmpty() && !url.startsWith("http")) url = "https://$url"
            if (url.isNotEmpty()) webView.loadUrl(url)
        }

        btnEnable.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnBackAction.setOnClickListener {
            if (rbWebMode.isChecked) {
                if (webView.canGoBack()) webView.goBack()
            } else {
                AutoClickService.instance?.performBackAction()
            }
        }

        btnPlusTarget.setOnClickListener {
            val service = AutoClickService.instance
            if (service == null) {
                Toast.makeText(this, "Accessibility Service ကို အရင်ဖွင့်ပါ", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (service.isPlusTargetVisible()) {
                service.hidePlusTarget()
                btnPlusTarget.text = "+ Target"
            } else {
                service.showPlusTarget()
                btnPlusTarget.text = "Hide +"
            }
        }

        btnRunScript.setOnClickListener {
            val script = etScriptBox.text.toString().trim()
            if (script.isEmpty()) {
                Toast.makeText(this, "ကုဒ်ထည့်ပါ", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (rbWebMode.isChecked) {
                // MODE 1: WebView (Website JS Only)
                val wrappedJs = """
                    (async function() {
                        const sleep = ms => new Promise(r => setTimeout(r, ms));
                        const clickText = txt => {
                            const q = String(txt).toLowerCase();
                            const els = document.querySelectorAll('button, a, [role="button"]');
                            for (const el of els) {
                                const t = ((el.innerText || '') + ' ' + (el.getAttribute('aria-label') || '')).toLowerCase();
                                if (t.includes(q)) { el.click(); return true; }
                            }
                            return false;
                        };
                        try {
                            $script
                        } catch (e) { console.error(e); }
                    })();
                """.trimIndent()
                webView.evaluateJavascript(wrappedJs, null)
                Toast.makeText(this, "WebView JS Run နေပါပြီ", Toast.LENGTH_SHORT).show()
            } else {
                // MODE 2: App / Game Script (AccessibilityService Only)
                val service = AutoClickService.instance
                if (service == null) {
                    Toast.makeText(this, "Accessibility Service ကို အရင်ဖွင့်ပါ", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                service.runScript(script)
                Toast.makeText(this, "App/Game Script Run နေပါပြီ", Toast.LENGTH_SHORT).show()
            }
        }

        btnStopScript.setOnClickListener {
            if (rbWebMode.isChecked) {
                webView.stopLoading()
            } else {
                AutoClickService.instance?.stopScript()
            }
            Toast.makeText(this, "ရပ်လိုက်ပါပြီ", Toast.LENGTH_SHORT).show()
        }

        loadInstalledApps()

        lvApps.setOnItemClickListener { _, _, position, _ ->
            val selectedApp = appList[position]
            val launchIntent = packageManager.getLaunchIntentForPackage(selectedApp.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
                startActivity(launchIntent)
            } else {
                Toast.makeText(this, "ဒီ app ကို ဖွင့်လို့မရပါ", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val service = AutoClickService.instance
        tvStatus.text = if (service != null) {
            "Accessibility Service: ဖွင့်ထားပါသည် ✅"
        } else {
            "Accessibility Service: ပိတ်ထားပါသည်"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        AutoClickService.instance?.stopScript()
    }

    private fun loadInstalledApps() {
        appList.clear()
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = pm.queryIntentActivities(mainIntent, PackageManager.MATCH_ALL)
        for (info in resolveInfos) {
            val pkg = info.activityInfo.packageName
            if (pkg == packageName) continue
            val appName = info.loadLabel(pm).toString()
            appList.add(AppItem(appName, pkg))
        }
        appList.sortBy { it.name.lowercase() }
        lvApps.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, appList.map { it.name })
    }
}
