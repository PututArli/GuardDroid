package com.guarddroid.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * Full-screen emergency lost-phone message that can appear over the lock screen
 * when triggered remotely via SMS (`<code> MSG <your message>`).
 */
class LostMessageActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            )
        }
        setContentView(R.layout.activity_lost_message)
        bindFromIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        bindFromIntent(intent)
    }

    private fun bindFromIntent(intent: Intent) {
        val message = intent.getStringExtra(EXTRA_MESSAGE).orEmpty().trim()
        val ownerPhone = intent.getStringExtra(EXTRA_PHONE).orEmpty().trim()

        val txtBody = findViewById<TextView>(R.id.txtLostMessageBody)
        val btnCall = findViewById<Button>(R.id.btnCallOwner)
        val btnClose = findViewById<Button>(R.id.btnCloseLostScreen)

        txtBody.text = if (message.isNotBlank()) {
            message
        } else {
            "Perangkat ini hilang dan dilindungi GuardDroid. Mohon hubungi pemilik untuk pengembalian."
        }

        if (ownerPhone.isNotBlank()) {
            btnCall.visibility = View.VISIBLE
            btnCall.text = "Hubungi Pemilik ($ownerPhone)"
            btnCall.setOnClickListener {
                val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(ownerPhone)}"))
                runCatching { startActivity(dial) }
            }
        } else {
            btnCall.visibility = View.GONE
        }

        btnClose.setOnClickListener { finish() }
    }

    companion object {
        const val EXTRA_MESSAGE = "lost_message"
        const val EXTRA_PHONE = "owner_phone"

        fun show(context: Context, message: String, ownerPhone: String) {
            val intent = Intent(context, LostMessageActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_MESSAGE, message)
                putExtra(EXTRA_PHONE, ownerPhone)
            }
            runCatching { context.startActivity(intent) }
        }
    }
}
