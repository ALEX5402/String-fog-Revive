package com.example.comicontrol

import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val decryptedSummary = buildString {
            appendLine("API Base URL: ${SecretConfig.apiBaseUrl}")
            appendLine("API Key: ${SecretConfig.apiKey}")
            append("Auth Header: ${SecretConfig.buildAuthHeader(SecretConfig.apiKey)}")
        }

        val paddingPx = (24 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(paddingPx, paddingPx, paddingPx, paddingPx)
        }

        val titleView = TextView(this).apply {
            text = "Decrypted Strings (Runtime)"
            textSize = 20f
        }

        val contentView = TextView(this).apply {
            text = decryptedSummary
            textSize = 15f
            setPadding(0, paddingPx / 2, 0, paddingPx)
        }

        val toastButton = Button(this).apply {
            text = "Show Toast Again"
            setOnClickListener { showDecryptedToast(decryptedSummary) }
        }

        container.addView(titleView)
        container.addView(contentView)
        container.addView(toastButton)
        setContentView(container)

        showDecryptedToast(decryptedSummary)
    }

    private fun showDecryptedToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }
}
