package com.dario.e46

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ScrollView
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
    private external fun parseDmeLiveDataNative(data: ByteArray): FloatArray

    private lateinit var bluetoothManager: com.dario.e46.BluetoothManager
    private val REQUEST_BT_PERMISSIONS = 101

    // Layout Container per visibilità dinamica
    private lateinit var layoutConnectionBox: View
    private lateinit var layoutDiagnosticPanel: View

    // Elementi UI - Engine & Powertrain (DME + EGS)
    private lateinit var tvConnectionStatus: TextView
    private lateinit var tvRpmValue: TextView
    private lateinit var tvTempValue: TextView
    private lateinit var tvOilTempValue: TextView
    private lateinit var tvVoltageValue: TextView
    private lateinit var tvGearValue: TextView

    // Elementi UI - DTC, GM5 e Controlli
    private lateinit var tvDtcList: TextView
    private lateinit var btnReadDtc: Button
    private lateinit var btnReadGm5: Button
    private lateinit var btnConnect: Button
    private lateinit var btnMockToggle: Button
    private lateinit var btnDisconnect: Button

    // Console Log UI
    private lateinit var tvLogConsole: TextView

    // Stato Moduli e Connessione
    private var isDmeAvailable = false
    private var isGm5Available = false
    private var isPollingActive = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        checkAndRequestBluetoothPermissions()

        // Inizializzazione dei Container Layout
        layoutConnectionBox = findViewById(R.id.layoutConnectionBox)
        layoutDiagnosticPanel = findViewById(R.id.layoutDiagnosticPanel)

        // Inizializzazione Widget Grafici
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        tvRpmValue = findViewById(R.id.tvRpmValue)
        tvTempValue = findViewById(R.id.tvTempValue)
        tvOilTempValue = findViewById(R.id.tvOilTempValue)
        tvVoltageValue = findViewById(R.id.tvVoltageValue)
        tvGearValue = findViewById(R.id.tvGearValue)

        tvDtcList = findViewById(R.id.tvDtcList)
        btnReadDtc = findViewById(R.id.btnReadDtc)
        btnReadGm5 = findViewById(R.id.btnReadGm5)
        btnConnect = findViewById(R.id.btnConnect)
        btnMockToggle = findViewById(R.id.btnMockToggle)
        btnDisconnect = findViewById(R.id.btnDisconnect)

        // Console Log
        tvLogConsole = findViewById(R.id.tvLogConsole)

        // Inizializzazione del BluetoothManager con supporto Log su UI e File TXT
        bluetoothManager = com.dario.e46.BluetoothManager(this) { logLine ->
            tvLogConsole.append("$logLine\n")
            val scroll = tvLogConsole.parent as? ScrollView
            scroll?.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }

        // Impostazione stato iniziale dell'interfaccia
        showInitialConnectionState()

        btnConnect.setOnClickListener {
            startBluetoothConnection()
        }

        btnMockToggle.setOnClickListener {
            startMockSimulation()
        }

        btnDisconnect.setOnClickListener {
            disconnectAndResetUI()
        }

        btnReadDtc.setOnClickListener {
            readDmeDtcErrors()
        }

        btnReadGm5.setOnClickListener {
            if (isGm5Available) {
                readGm5Status()
            } else {
                Toast.makeText(this, "GM5 non disponibile (Interfaccia OBD solo Pin 7)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showInitialConnectionState() {
        layoutConnectionBox.visibility = View.VISIBLE
        layoutDiagnosticPanel.visibility = View.GONE
        tvConnectionStatus.text = "In attesa di connessione..."
        tvConnectionStatus.setTextColor(ContextCompat.getColor(this, R.color.text_gray))
    }

    private fun showActiveDiagnosticState() {
        layoutConnectionBox.visibility = View.GONE
        layoutDiagnosticPanel.visibility = View.VISIBLE
    }

    private fun disconnectAndResetUI() {
        isPollingActive = false
        bluetoothManager.isMockMode = false
        bluetoothManager.close()

        tvRpmValue.text = "0"
        tvTempValue.text = "-- °C"
        tvOilTempValue.text = "-- °C"
        tvVoltageValue.text = "-- V"
        tvGearValue.text = "--"
        tvDtcList.text = "Premere 'Leggi Errori DME' per scansionare."

        showInitialConnectionState()
        Toast.makeText(this, "Disconnesso", Toast.LENGTH_SHORT).show()
    }

    private fun checkAndRequestBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val permissionsToRequest = mutableListOf<String>()

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
            }

            if (permissionsToRequest.isNotEmpty()) {
                ActivityCompat.requestPermissions(this, permissionsToRequest.toTypedArray(), REQUEST_BT_PERMISSIONS)
                return false
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQUEST_BT_PERMISSIONS)
                return false
            }
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun startBluetoothConnection() {
        if (!checkAndRequestBluetoothPermissions()) {
            Toast.makeText(this, "Concedi i permessi Bluetooth per proseguire", Toast.LENGTH_SHORT).show()
            return
        }

        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter

        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(this, "Attiva il Bluetooth sul telefono!", Toast.LENGTH_SHORT).show()
            return
        }

        val pairedDevices: Set<BluetoothDevice>? = adapter.bondedDevices
        val elmDevice = pairedDevices?.firstOrNull {
            it.name?.contains("OBD", ignoreCase = true) == true ||
                    it.name?.contains("ELM", ignoreCase = true) == true ||
                    it.name?.contains("POWER", ignoreCase = true) == true
        }

        if (elmDevice == null) {
            tvConnectionStatus.text = "Nessun dispositivo OBD/ELM327 trovato!"
            return
        }

        tvConnectionStatus.text = "Connessione a ${elmDevice.name}..."

        thread {
            val success = bluetoothManager.connectToDevice(elmDevice)
            runOnUiThread {
                if (success) {
                    showActiveDiagnosticState()
                    tvConnectionStatus.text = "Connesso! Scansione moduli K-Line in corso..."
                    detectVehicleModules()
                } else {
                    tvConnectionStatus.text = "Errore di connessione Bluetooth."
                    tvConnectionStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                }
            }
        }
    }

    private fun startMockSimulation() {
        bluetoothManager.isMockMode = true
        showActiveDiagnosticState()

        tvConnectionStatus.text = "SIMULATORE OFFLINE ATTIVO"
        tvConnectionStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_blue_light))

        isGm5Available = true
        btnReadGm5.isEnabled = true
        btnReadGm5.alpha = 1.0f

        startMockPolling()
    }

    private fun detectVehicleModules() {
        thread {
            // Ping DME via DS2 (invio stringa HEX ASCII)
            val dmePing = byteArrayOf(0x12.toByte(), 0x04.toByte(), 0x00.toByte(), 0x16.toByte())
            bluetoothManager.sendDs2Frame(dmePing)
            Thread.sleep(200)
            val bufferDme = ByteArray(32)
            val readDme = bluetoothManager.readDs2Response(bufferDme)

            // Se DS2 non risponde, tentiamo fallback PID OBD-II standard (0100)
            if (readDme <= 0) {
                bluetoothManager.sendDs2Frame("0100".toByteArray())
                Thread.sleep(200)
                val readObdFallback = bluetoothManager.readDs2Response(bufferDme)
                isDmeAvailable = readObdFallback > 0
            } else {
                isDmeAvailable = true
            }

            // Ping GM5 via DS2 (Pin 8)
            val gm5Ping = byteArrayOf(0x00.toByte(), 0x04.toByte(), 0x00.toByte(), 0x04.toByte())
            bluetoothManager.sendDs2Frame(gm5Ping)
            Thread.sleep(200)
            val bufferGm5 = ByteArray(32)
            val readGm5 = bluetoothManager.readDs2Response(bufferGm5)

            isGm5Available = readGm5 > 0 && bufferGm5[0] != 0x3F.toByte()

            runOnUiThread {
                if (isDmeAvailable && !isGm5Available) {
                    tvConnectionStatus.text = "ONLINE: Pin 7 Attivo (DME N42 + EGS)"
                    tvConnectionStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
                    btnReadGm5.isEnabled = false
                    btnReadGm5.alpha = 0.4f
                    startPowertrainPolling()
                } else if (isDmeAvailable && isGm5Available) {
                    tvConnectionStatus.text = "ONLINE: Pin 7+8 Attivi (DME, EGS e GM5 OK)"
                    tvConnectionStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_dark))
                    btnReadGm5.isEnabled = true
                    btnReadGm5.alpha = 1.0f
                    startPowertrainPolling()
                } else {
                    tvConnectionStatus.text = "Nessuna risposta dalla K-Line. Quadro acceso (Posizione 2)?"
                    tvConnectionStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_orange_dark))
                }
            }
        }
    }

    private fun startPowertrainPolling() {
        if (isPollingActive) return
        isPollingActive = true

        thread {
            val dmeRequest = byteArrayOf(0x12.toByte(), 0x04.toByte(), 0x00.toByte(), 0x16.toByte())
            val egsRequest = byteArrayOf(0x32.toByte(), 0x04.toByte(), 0x00.toByte(), 0x36.toByte())

            while (isPollingActive && !bluetoothManager.isMockMode) {
                // Interrogazione DME (DS2)
                bluetoothManager.sendDs2Frame(dmeRequest)
                val dmeBuffer = ByteArray(64)
                val dmeBytes = bluetoothManager.readDs2Response(dmeBuffer)

                if (dmeBytes > 0) {
                    val parsedDme = parseDmeLiveDataNative(dmeBuffer.copyOf(dmeBytes))
                    if (parsedDme[0] == 1.0f) {
                        runOnUiThread {
                            tvRpmValue.text = parsedDme[1].toInt().toString()
                            tvTempValue.text = "${parsedDme[2].toInt()} °C"
                            tvOilTempValue.text = "${parsedDme[3].toInt()} °C"
                            tvVoltageValue.text = "%.1f V".format(parsedDme[4])
                        }
                    }
                } else {
                    // Fallback OBD-II Standard se DS2 non risponde
                    pollObdStandardRpm()
                }

                Thread.sleep(100)

                // Interrogazione EGS Cambio
                bluetoothManager.sendDs2Frame(egsRequest)
                val egsBuffer = ByteArray(32)
                val egsBytes = bluetoothManager.readDs2Response(egsBuffer)

                if (egsBytes > 0) {
                    val gearString = parseEgsGearPosition(egsBuffer.copyOf(egsBytes))
                    runOnUiThread {
                        tvGearValue.text = gearString
                    }
                }

                Thread.sleep(150)
            }
        }
    }

    private fun pollObdStandardRpm() {
        // PID 010C per Giri Motore
        bluetoothManager.sendDs2Frame("010C".toByteArray())
        val buffer = ByteArray(64)
        val bytes = bluetoothManager.readDs2Response(buffer)
        if (bytes > 0) {
            val response = String(buffer, 0, bytes).replace(" ", "")
            if (response.contains("410C") && response.length >= 8) {
                val hexA = response.substring(4, 6).toIntOrNull(16) ?: 0
                val hexB = response.substring(6, 8).toIntOrNull(16) ?: 0
                val rpm = ((hexA * 256) + hexB) / 4
                runOnUiThread {
                    tvRpmValue.text = rpm.toString()
                }
            }
        }
    }

    private fun readDmeDtcErrors() {
        tvDtcList.text = "Lettura memoria guasti in corso..."

        if (bluetoothManager.isMockMode) {
            tvDtcList.postDelayed({
                tvDtcList.text = "SIMULATORE - Guasti DME N42 (2):\n• 2782: Sensore Albero a Camme Scarico\n• 2731: Valvetronic - Servomotore Limes"
            }, 400)
            return
        }

        thread {
            val dtcRequest = byteArrayOf(0x12.toByte(), 0x04.toByte(), 0x07.toByte(), 0x11.toByte())
            bluetoothManager.sendDs2Frame(dtcRequest)

            val buffer = ByteArray(64)
            val bytesRead = bluetoothManager.readDs2Response(buffer)

            runOnUiThread {
                if (bytesRead > 0) {
                    val dtcText = parseDmeDtcResponse(buffer.copyOf(bytesRead))
                    tvDtcList.text = dtcText
                } else {
                    tvDtcList.text = "Nessuna risposta dalla DME per la lettura DTC."
                }
            }
        }
    }

    private fun parseDmeDtcResponse(buffer: ByteArray): String {
        if (buffer.size < 4) return "Errore pacchetto risposte DTC."

        val errorCount = buffer[3].toInt() and 0xFF
        if (errorCount == 0) return "Nessun errore presente in memoria (DTC 0)."

        var result = "Guasti Rilevati: $errorCount\n"
        var index = 4
        var errorNum = 1

        while (index + 1 < buffer.size && errorNum <= errorCount) {
            val codeHigh = buffer[index].toInt() and 0xFF
            val codeLow = buffer[index + 1].toInt() and 0xFF
            val hexCode = "%02X%02X".format(codeHigh, codeLow)

            result += "• Codice Hex: 0x$hexCode\n"
            index += 2
            errorNum++
        }

        return result
    }

    private fun parseEgsGearPosition(buffer: ByteArray): String {
        if (buffer.size < 5) return "--"
        val rawGearByte = buffer[3].toInt() and 0xFF

        return when (rawGearByte) {
            0x00 -> "P"
            0x01 -> "R"
            0x02 -> "N"
            0x03 -> "D"
            0x04 -> "M1"
            0x05 -> "M2"
            0x06 -> "M3"
            0x07 -> "M4"
            0x08 -> "M5"
            0x09 -> "S"
            else -> "D"
        }
    }

    private fun startMockPolling() {
        if (isPollingActive) return
        isPollingActive = true

        thread {
            var mockRpm = 750
            var increasing = true
            val gears = arrayOf("P", "R", "N", "D", "M1", "M2", "M3")
            var gearIndex = 0

            while (isPollingActive && bluetoothManager.isMockMode) {
                if (increasing) {
                    mockRpm += 120
                    if (mockRpm >= 3500) increasing = false
                } else {
                    mockRpm -= 120
                    if (mockRpm <= 750) {
                        increasing = true
                        gearIndex = (gearIndex + 1) % gears.size
                    }
                }

                val currentGear = gears[gearIndex]

                runOnUiThread {
                    tvRpmValue.text = mockRpm.toString()
                    tvTempValue.text = "92 °C"
                    tvOilTempValue.text = "88 °C"
                    tvVoltageValue.text = "13.8 V"
                    tvGearValue.text = currentGear
                }

                Thread.sleep(150)
            }
        }
    }

    private fun readGm5Status() {
        thread {
            val gm5Cmd = byteArrayOf(0x00.toByte(), 0x04.toByte(), 0x00.toByte(), 0x04.toByte())
            bluetoothManager.sendDs2Frame(gm5Cmd)
            val buffer = ByteArray(32)
            val bytes = bluetoothManager.readDs2Response(buffer)

            runOnUiThread {
                if (bytes > 0) {
                    Toast.makeText(this, "GM5 Risposta ricevuta: $bytes byte", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Errore lettura GM5", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BT_PERMISSIONS) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Permesso Bluetooth concesso!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Permesso negato: l'app non può dialogare con l'OBD", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isPollingActive = false
        bluetoothManager.close()
    }
}