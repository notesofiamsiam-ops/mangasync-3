package com.example.mangasync

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {

    private lateinit var tvLocalIp: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvStatusDetail: TextView
    private lateinit var btnStartHost: Button
    private lateinit var etHostIp: EditText
    private lateinit var btnConnect: Button
    private lateinit var btnDisconnect: Button
    private lateinit var btnOverlayPermission: Button
    private lateinit var btnAccessibilityPermission: Button
    private lateinit var btnStartDot: Button

    private val statusListener: (Boolean, String) -> Unit = { connected, detail ->
        updateConnectionUi(connected, detail)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvLocalIp = findViewById(R.id.tvLocalIp)
        tvStatus = findViewById(R.id.tvStatus)
        tvStatusDetail = findViewById(R.id.tvStatusDetail)
        btnStartHost = findViewById(R.id.btnStartHost)
        etHostIp = findViewById(R.id.etHostIp)
        btnConnect = findViewById(R.id.btnConnect)
        btnDisconnect = findViewById(R.id.btnDisconnect)
        btnOverlayPermission = findViewById(R.id.btnOverlayPermission)
        btnAccessibilityPermission = findViewById(R.id.btnAccessibilityPermission)
        btnStartDot = findViewById(R.id.btnStartDot)

        btnStartHost.setOnClickListener {
            tvLocalIp.text = getLocalIpAddress()
            TcpSyncManager.startServer()
        }

        btnConnect.setOnClickListener {
            val hostIp = etHostIp.text.toString().trim()
            if (hostIp.isEmpty()) {
                Toast.makeText(this, "Enter Host IP address", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            TcpSyncManager.connectToHost(hostIp)
        }

        btnDisconnect.setOnClickListener {
            TcpSyncManager.disconnect()
        }

        btnOverlayPermission.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnAccessibilityPermission.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnStartDot.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Please grant 'Display over other apps' first",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            if (!RemoteClickAccessibilityService.isEnabled(this)) {
                Toast.makeText(
                    this,
                    "Enable Accessibility Service so taps can pass through",
                    Toast.LENGTH_SHORT
                ).show()
            }

            requestNotificationPermissionIfNeeded()

            if (FloatingDotService.instance != null) {
                stopService(Intent(this, FloatingDotService::class.java))
            } else {
                val serviceIntent = Intent(this, FloatingDotService::class.java)
                startForegroundService(serviceIntent)
            }
            btnStartDot.postDelayed({ refreshPermissionAndServiceUi() }, 200L)
        }
    }

    override fun onResume() {
        super.onResume()
        tvLocalIp.text = getLocalIpAddress()
        TcpSyncManager.addStatusListener(statusListener)
        refreshPermissionAndServiceUi()
    }

    override fun onPause() {
        super.onPause()
        TcpSyncManager.removeStatusListener(statusListener)
    }

    private fun updateConnectionUi(connected: Boolean, detail: String) {
        if (connected) {
            tvStatus.text = "Connected"
            tvStatus.setTextColor(Color.parseColor("#2E7D32"))
        } else {
            tvStatus.text = "Disconnected"
            tvStatus.setTextColor(Color.parseColor("#C62828"))
        }
        tvStatusDetail.text = detail
    }

    private fun refreshPermissionAndServiceUi() {
        val overlayGranted = Settings.canDrawOverlays(this)
        btnOverlayPermission.text = if (overlayGranted) {
            "Display Over Other Apps: Granted"
        } else {
            "Grant Display Over Other Apps"
        }

        val accessibilityEnabled = RemoteClickAccessibilityService.isEnabled(this)
        btnAccessibilityPermission.text = if (accessibilityEnabled) {
            "Accessibility Service: Enabled"
        } else {
            "Enable Accessibility Service"
        }

        btnStartDot.text = if (FloatingDotService.instance != null) {
            "Stop Floating Dot"
        } else {
            "Start Floating Dot"
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
    }

    private fun getLocalIpAddress(): String {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            var fallbackIp: String? = null

            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback) continue
                val name = intf.name.lowercase()
                for (addr in intf.inetAddresses.toList()) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        // Prefer Wi-Fi (wlan) or Hotspot (ap/swlan) interfaces
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")) {
                            return ip
                        }
                        if (fallbackIp == null) {
                            fallbackIp = ip
                        }
                    }
                }
            }
            fallbackIp ?: "Unavailable (Check Wi-Fi/Hotspot)"
        } catch (e: Exception) {
            "Unavailable"
        }
    }
}