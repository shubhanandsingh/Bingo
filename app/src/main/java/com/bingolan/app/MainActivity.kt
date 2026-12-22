package com.bingolan.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var urlText: TextView
    private val handler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        requestNotificationPermissionIfNeeded()

        // Start embedded server service
        val serviceIntent = Intent(this, BingoServerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }

        // Build UI programmatically (Top Host Bar + Fullscreen WebView)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0b1120"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0f172a"))
            setPadding(24, 18, 24, 18)
        }

        urlText = TextView(this).apply {
            text = "Friends join: http://${BingoServerService.getLanIpAddress()}:${BingoServerService.PORT}"
            setTextColor(Color.parseColor("#fbbf24"))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val copyBtn = Button(this).apply {
            text = "COPY"
            textSize = 11f
            setOnClickListener {
                val lanUrl = "http://${BingoServerService.getLanIpAddress()}:${BingoServerService.PORT}"
                urlText.text = "Friends join: $lanUrl"
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Bingo URL", lanUrl))
                Toast.makeText(this@MainActivity, "Copied $lanUrl", Toast.LENGTH_SHORT).show()
            }
        }

        val refreshBtn = Button(this).apply {
            text = "IP"
            textSize = 11f
            setOnClickListener {
                val lanUrl = "http://${BingoServerService.getLanIpAddress()}:${BingoServerService.PORT}"
                urlText.text = "Friends join: $lanUrl"
                Toast.makeText(this@MainActivity, "Updated IP: $lanUrl", Toast.LENGTH_SHORT).show()
            }
        }

        topBar.addView(urlText)
        topBar.addView(copyBtn)
        topBar.addView(refreshBtn)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
            setBackgroundColor(Color.parseColor("#0b1120"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
        }

        root.addView(topBar)
        root.addView(webView)
        setContentView(root)

        // Wait briefly for Ktor CIO server to bind port 8080, then load game
        loadGameWhenReady(attempts = 0)
    }

    private fun loadGameWhenReady(attempts: Int) {
        if (BingoServerService.isRunning || attempts >= 20) {
            urlText.text = "Friends join: http://${BingoServerService.getLanIpAddress()}:${BingoServerService.PORT}"
            webView.loadUrl("http://127.0.0.1:${BingoServerService.PORT}/")
        } else {
            handler.postDelayed({ loadGameWhenReady(attempts + 1) }, 250)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    101
                )
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (isFinishing) {
            stopService(Intent(this, BingoServerService::class.java))
        }
        super.onDestroy()
    }
}
