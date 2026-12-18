package com.shiyam.jarvis

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class MainActivity : Activity(), JarvisBus.Listener {
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var response: TextView
    private lateinit var overlayButton: Button
    private lateinit var accessibilityButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status)
        transcript = findViewById(R.id.transcript)
        response = findViewById(R.id.response)
        overlayButton = findViewById(R.id.overlay)
        accessibilityButton = findViewById(R.id.accessibility)

        findViewById<Button>(R.id.start).setOnClickListener { requestAndStart() }
        findViewById<Button>(R.id.stop).setOnClickListener {
            stopService(Intent(this, WakeWordService::class.java))
            JarvisBus.update(status = JarvisBus.STANDBY)
        }
        overlayButton.setOnClickListener {
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
        }

        accessibilityButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        // Android 15 draws apps edge-to-edge, so keep the control panel above the navigation bar.
        val panel = findViewById<View>(R.id.panel)
        val side = dp(20)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            panel.setPadding(side, dp(40), side, bars.bottom + dp(16))
            insets
        }
    }

    override fun onStart() {
        super.onStart()
        JarvisBus.activityVisible = true
        JarvisBus.listener = this
        onState(JarvisBus.status, JarvisBus.transcript, JarvisBus.response)
    }

    override fun onResume() {
        super.onResume()
        // The overlay permission only helps background launches on Android 10-14.
        val needsOverlay = Build.VERSION.SDK_INT < 35 && !Settings.canDrawOverlays(this)
        overlayButton.visibility = if (needsOverlay) View.VISIBLE else View.GONE
        accessibilityButton.visibility =
            if (JarvisAccessibilityService.instance == null) View.VISIBLE else View.GONE
    }

    override fun onStop() {
        JarvisBus.activityVisible = false
        if (JarvisBus.listener === this) JarvisBus.listener = null
        super.onStop()
    }

    override fun onState(status: String, transcript: String, response: String) {
        this.status.text = status
        this.transcript.text = transcript
        this.response.text = response
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun requestAndStart() {
        val wanted = if (Build.VERSION.SDK_INT >= 33)
            arrayOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.POST_NOTIFICATIONS,
                Manifest.permission.READ_CONTACTS
            )
        else arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS)
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startWakeService()
        else ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQUEST_PERMISSIONS)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        // Only the microphone is mandatory; notifications are nice to have.
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (micGranted) startWakeService()
        else JarvisBus.update(status = "MICROPHONE PERMISSION REQUIRED")
    }

    private fun startWakeService() {
        JarvisBus.update(status = "JARVIS VOICE SERVICE STARTING")
        ContextCompat.startForegroundService(this, Intent(this, WakeWordService::class.java))
    }

    private companion object {
        const val REQUEST_PERMISSIONS = 101
    }
}
