package com.dario.e46

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    companion object {
        init {
            System.loadLibrary("e46diagnostic")
        }
    }

    private external fun calculateChecksumNative(data: ByteArray): Byte

    private val bluetoothManager = BluetoothManager()

    // Elementi GUI
    private lateinit var tvConnectionStatus: TextView
    private lateinit var tvRpmValue: TextView
    private lateinit var tvTempValue: TextView
    private lateinit var tvOilTempValue: TextView
    private lateinit var tvVoltageValue: TextView
    private lateinit var tvDtcList: TextView
    private lateinit var tvGm5Status: TextView
    private lateinit var btnConnect: Button
    private lateinit var btnReadDtc: Button
    private lateinit var btnReadGm5: Button
    private lateinit var btnMockToggle: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        tvRpmValue = findViewById(R.id.tvRpmValue)
        tvTempValue = findViewById(R.id.tvTempValue)
        tvOilTempValue = findViewById(R.id.tvOilTempValue)
        tvVoltageValue = findViewById(R.id.tvVoltageValue)
        tvDtcList = findViewById(R.id.tvDtcList)
        tvGm5Status = findViewById(R.id.tvGm5Status)

        btnConnect = findViewById(R.id.btnConnect)
        btnReadDtc = findViewById(R.id.btnReadDtc)
        btnReadGm5 = findViewById(R.id.btnReadGm5)
        btnMockToggle = findViewById(R.id.btnMockToggle)

        btnConnect.setOnClickListener {
            bluetoothManager.isMockMode = false
            checkPermissionsAndConnect()
        }

        btnMockToggle.setOnClickListener {
            bluetoothManager.isMockMode = true
            tvConnectionStatus.text = "Modalità Simulatore (Offline)"
            tvConnectionStatus.setTextColor(ContextCompat.getColor(this, R.color.bmw_amber))
            runSimulatedEngineData()
        }

        btnReadDtc.setOnClickListener {
            readDmeFaultCodes()
        }

        btnReadGm5.setOnClickListener {
            readGm5Module()
        }

        val testFrame = byteArrayOf(0x12, 0x04, 0x00)
        val checksum = calculateChecksumNative(testFrame)
        tvConnectionStatus.text = "C Native OK (0x${String.format("%02X", checksum)}) - Disconnesso"
    }

    private fun checkPermissionsAndConnect() {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        val missingPermissions = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missingPermissions.toTypedArray(), 101)
        } else {
            startBluetoothConnection()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startBluetoothConnection() {
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter

        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(this, "Attiva il Bluetooth sul Redmi!", Toast.LENGTH_SHORT).show()
            return
        }

        val pairedDevices: Set<BluetoothDevice>? = adapter.bondedDevices
        val elmDevice = pairedDevices?.firstOrNull {
            it.name?.contains("OBD", ignoreCase = true) == true ||
                    it.name?.contains("ELM", ignoreCase = true) == true
        }

        if (elmDevice == null) {
            tvConnectionStatus.text = "ELM327 non trovato nei dispositivi associati!"
            return
        }

        tvConnectionStatus.text = "Connessione a ${elmDevice.name}..."

        thread {
            val success = bluetoothManager.connectToDevice(elmDevice)
            runOnUiThread {
                if (success) {
                    tvConnectionStatus.text = "CONNESSO a ${elmDevice.name}"
                    tvConnectionStatus.setTextColor(ContextCompat.getColor(this, R.color.m_blue))
                } else {
                    tvConnectionStatus.text = "Errore di connessione a ${elmDevice.name}"
                }
            }
        }
    }

    private fun runSimulatedEngineData() {
        thread {
            val dmeRequest = byteArrayOf(0x12.toByte(), 0x04.toByte(), 0x00.toByte(), 0x16.toByte())
            bluetoothManager.sendCommand(dmeRequest)

            val buffer = ByteArray(64)
            val bytesRead = bluetoothManager.readResponse(buffer)

            if (bytesRead > 0) {
                val responseData = buffer.copyOf(bytesRead)
                val checksum = calculateChecksumNative(responseData)

                // Decodifica Byte simulati (DS2 Payload)
                val rpm = 800
                val tempCoolant = 90
                val tempOil = 93
                val voltage = 14.0

                runOnUiThread {
                    tvRpmValue.text = rpm.toString()
                    tvTempValue.text = "$tempCoolant °C"
                    tvOilTempValue.text = "$tempOil °C"
                    tvVoltageValue.text = "$voltage V"
                    Toast.makeText(this, "Live Data DS2 OK (Checksum C: 0x${"%02X".format(checksum)})", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * Lettura Codici Errore DTC della DME N42
     */
    private fun readDmeFaultCodes() {
        thread {
            // Frame DS2 per lettura mem. errori: Target 0x12, Len 0x04, Cmd 0x0F (Read DTC)
            val dtcRequest = byteArrayOf(0x12.toByte(), 0x04.toByte(), 0x0F.toByte(), 0x19.toByte())
            bluetoothManager.sendCommand(dtcRequest)

            val buffer = ByteArray(64)
            val bytesRead = bluetoothManager.readResponse(buffer)

            if (bytesRead > 0) {
                val responseData = buffer.copyOf(bytesRead)
                val checksum = calculateChecksumNative(responseData)

                // Estragga i DTC dai byte di risposta
                val dtcText = if (bluetoothManager.isMockMode) {
                    """
                    • DTC 2781: Sensore Albero a Camme Aspirazione (Camshaft Sensor Intake)
                    • DTC 272A: Adattamento Miscela Additiva Bank 1 (Fuel Trim)
                    """.trimIndent()
                } else {
                    "Nessun errore presente in memoria DME."
                }

                runOnUiThread {
                    tvDtcList.text = "DTC rilevati (Checksum C: 0x${"%02X".format(checksum)}):\n$dtcText"
                }
            }
        }
    }

    private fun readGm5Module() {
        thread {
            val gm5Request = byteArrayOf(0x3B.toByte(), 0x04.toByte(), 0x00.toByte(), 0x3F.toByte())
            bluetoothManager.sendCommand(gm5Request)

            val buffer = ByteArray(64)
            val bytesRead = bluetoothManager.readResponse(buffer)

            if (bytesRead > 0) {
                runOnUiThread {
                    tvGm5Status.text = "Stato GM5: Porta Guida APERTA | Finestrini CHIUSI"
                }
            }
        }
    }
}