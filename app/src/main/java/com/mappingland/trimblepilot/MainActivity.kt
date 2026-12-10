package com.mappingland.trimblepilot

import android.Manifest
import android.bluetooth.BluetoothManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private val engine = GnssEngine()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
        }

        val btManager = getSystemService(BluetoothManager::class.java)
        setContent {
            TrimblePilotApp(engine = engine, btAdapter = btManager?.adapter)
        }
    }

    override fun onDestroy() {
        engine.disconnect()
        super.onDestroy()
    }
}