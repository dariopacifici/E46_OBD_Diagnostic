package com.dario.e46

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var bluetoothManager: BluetoothManager

    @Volatile
    private var isPolling = false

    // Viste di layout principali
    private lateinit var tvConnectionStatus: TextView
    private lateinit var layoutConnectionBox: CardView
    private lateinit var layoutDiagnosticPanel: LinearLayout

    // Componenti Powertrain (DME)
    private lateinit var tvRpmValue: TextView
    private lateinit var tvTempValue: TextView
    private lateinit var tvThrottleValue: TextView
    private lateinit var tvVoltageValue: TextView

    // Componenti DTC & GM5
    private lateinit var tvDtcList: TextView
    private lateinit var tvGm5Status: TextView
    private lateinit var tvLogConsole: TextView

    // Pulsanti
    private lateinit var btnConnect: Button
    private lateinit var btnMockToggle: Button
    private lateinit var btnReadDtc: Button
    private lateinit var btnReadGm5: Button
    private lateinit var btnDisconnect: Button

    private val REQUEST_BT_PERMISSIONS = 101

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()

        // Inizializzazione manager con tracciamento log
        bluetoothManager = BluetoothManager(this) { logMessage ->
            logToConsole(logMessage)
        }

        btnConnect.setOnClickListener {
            if (checkAndRequestBluetoothPermissions()) {
                startSession(isMock = false)
            }
        }

        btnMockToggle.setOnClickListener {
            startSession(isMock = true)
        }

        btnReadDtc.setOnClickListener {
            thread {
                val wasPolling = isPolling
                isPolling = false
                logToConsole("[DTC] Sospensione loop di telemetria...")

                runOnUiThread { tvDtcList.text = "Lettura codici errore in corso..." }
                Thread.sleep(400)

                logToConsole("[DTC] Invio comando Mode 03...")
                val dtcRx = bluetoothManager.sendCommandAndAwaitPrompt("03", timeoutMs = 3000)
                logToConsole("[DTC] Risposta ricevuta: $dtcRx")

                runOnUiThread {
                    parseDtcResponse(dtcRx)
                }

                if (wasPolling && bluetoothManager.isConnected) {
                    Thread.sleep(300)
                    isPolling = true
                    startLiveMonitoringLoop()
                }
            }
        }

        btnReadGm5.setOnClickListener {
            thread {
                val wasPolling = isPolling
                isPolling = false
                logToConsole("[GM5] Sospensione loop per lettura K-Line Pin 8...")
                Thread.sleep(400)

                val response = bluetoothManager.sendCommandAndAwaitPrompt("0100", timeoutMs = 2000)
                logToConsole("[GM5] Risposta ricevuta: $response")

                runOnUiThread {
                    tvGm5Status.text = "Stato GM5 (Pin 8): In attesa di ponte Pin 7-8\nRx: $response"
                }

                if (wasPolling && bluetoothManager.isConnected) {
                    Thread.sleep(300)
                    isPolling = true
                    startLiveMonitoringLoop()
                }
            }
        }

        btnDisconnect.setOnClickListener {
            stopSession()
        }
    }

    private fun initViews() {
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        layoutConnectionBox = findViewById(R.id.layoutConnectionBox)
        layoutDiagnosticPanel = findViewById(R.id.layoutDiagnosticPanel)

        tvRpmValue = findViewById(R.id.tvRpmValue)
        tvTempValue = findViewById(R.id.tvTempValue)
        tvThrottleValue = findViewById(R.id.tvThrottleValue)
        tvVoltageValue = findViewById(R.id.tvVoltageValue)

        tvDtcList = findViewById(R.id.tvDtcList)
        tvGm5Status = findViewById(R.id.tvGm5Status)
        tvLogConsole = findViewById(R.id.tvLogConsole)

        btnConnect = findViewById(R.id.btnConnect)
        btnMockToggle = findViewById(R.id.btnMockToggle)
        btnReadDtc = findViewById(R.id.btnReadDtc)
        btnReadGm5 = findViewById(R.id.btnReadGm5)
        btnDisconnect = findViewById(R.id.btnDisconnect)
    }

    private fun logToConsole(message: String) {
        val timestamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        val formattedMessage = "[$timestamp] $message"

        runOnUiThread {
            tvLogConsole.append("$formattedMessage\n")

            tvLogConsole.post {
                val scrollAmount = tvLogConsole.layout?.let {
                    it.getLineTop(tvLogConsole.lineCount) - tvLogConsole.height
                } ?: 0
                if (scrollAmount > 0) {
                    tvLogConsole.scrollTo(0, scrollAmount)
                }
            }
        }

        // Scrittura sicura senza generare decine di Thread bloccanti
        writeLogToFile(formattedMessage)
    }

    private fun writeLogToFile(message: String) {
        // Rimosso il thread { } interno per evitare congestione I/O del sistema
        try {
            val logFile = File(getExternalFilesDir(null), "e46_diag_log.txt")
            FileOutputStream(logFile, true).use { output ->
                output.write("$message\n".toByteArray(Charsets.UTF_8))
            }
        } catch (e: Exception) {
            // Ignora eventuali micro-errori di I/O sul log file per non bloccare l'app
        }
    }

    private fun checkAndRequestBluetoothPermissions(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val permissionsToRequest = mutableListOf<String>()

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            }

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
            }

            if (permissionsToRequest.isNotEmpty()) {
                logToConsole("[PERMESSI] Richiesta permessi Bluetooth 12+ a schermo...")
                ActivityCompat.requestPermissions(
                    this,
                    permissionsToRequest.toTypedArray(),
                    REQUEST_BT_PERMISSIONS
                )
                return false
            }
        }
        return true
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BT_PERMISSIONS) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                logToConsole("[PERMESSI] Permessi concessi dall'utente.")
                startSession(isMock = false)
            } else {
                logToConsole("[ERRORE] Permessi Bluetooth negati.")
                tvConnectionStatus.text = "Errore: Permessi necessari non concessi."
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startSession(isMock: Boolean) {
        bluetoothManager.isMockMode = isMock

        thread {
            try {
                logToConsole("----------------------------------------")
                logToConsole("[AVVIO] Avvio sessione (Mock: $isMock)...")

                val deviceToConnect: BluetoothDevice? = if (!isMock) {
                    val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
                    if (bluetoothAdapter == null) {
                        logToConsole("[ERRORE] Bluetooth non supportato su questo dispositivo.")
                        null
                    } else if (!bluetoothAdapter.isEnabled) {
                        logToConsole("[ERRORE] Il Bluetooth è disattivato sul telefono.")
                        null
                    } else {
                        val bonded = bluetoothAdapter.bondedDevices
                        logToConsole("[BT] Dispositivi associati trovati: ${bonded.size}")
                        bonded.forEach { dev ->
                            logToConsole("[BT] -> Nome: ${dev.name} | MAC: ${dev.address}")
                        }

                        val target = bonded.firstOrNull {
                            it.name?.contains("OBD", ignoreCase = true) == true ||
                                    it.address.equals("00:1D:A5:00:01:69", ignoreCase = true)
                        }

                        if (target == null) {
                            logToConsole("[ERRORE] Nessun dispositivo OBD o 00:1D:A5:00:01:69 trovato nei dispositivi associati!")
                        } else {
                            logToConsole("[BT] Dispositivo target individuato: ${target.name} (${target.address})")
                        }
                        target
                    }
                } else {
                    null
                }

                if (!isMock && deviceToConnect == null) {
                    runOnUiThread {
                        tvConnectionStatus.text = "Errore: Dispositivo OBDII non trovato associato!"
                    }
                    return@thread
                }

                logToConsole("[CONNESSIONE] Tentativo apertura socket RFCOMM...")
                val connected = bluetoothManager.connectToDevice(deviceToConnect)

                runOnUiThread {
                    if (connected) {
                        logToConsole("[ESITO] Connessione riuscita!")
                        tvConnectionStatus.text = if (isMock) "Connesso (Simulatore)" else "Connesso a OBDII Bluetooth"
                        layoutConnectionBox.visibility = View.GONE
                        layoutDiagnosticPanel.visibility = View.VISIBLE
                        isPolling = true
                        startLiveMonitoringLoop()
                    } else {
                        logToConsole("[ESITO] Connessione fallita.")
                        tvConnectionStatus.text = "Connessione fallita. Controlla il log."
                    }
                }
            } catch (e: Exception) {
                logToConsole("[ECCEZIONE CRITICA] Errore in startSession: ${e.localizedMessage}")
                e.printStackTrace()
            }
        }
    }

    private fun stopSession() {
        logToConsole("[STOP] Disconnessione e chiusura risorse...")
        isPolling = false
        bluetoothManager.close()
        layoutDiagnosticPanel.visibility = View.GONE
        layoutConnectionBox.visibility = View.VISIBLE
        tvConnectionStatus.text = "Disconnesso"
    }

    private fun startLiveMonitoringLoop() {
        logToConsole("[LOOP] Avvio ciclo di telemetria live...")
        thread {
            var isFirstIteration = true

            // Piccola pausa (300ms) prima di inviare comandi dopo l'inizializzazione del socket
            Thread.sleep(600)

            while (isPolling && bluetoothManager.isConnected) {
                try {
                    // 1. Giri Motore (010C)
                    val rpmTimeout = if (isFirstIteration) 3000L else 1200L
                    logToConsole("[TX] -> 010C")
                    val rpmRx = bluetoothManager.sendCommandAndAwaitPrompt("010C", rpmTimeout)
                    logToConsole("[RX] <- $rpmRx")

                    if (!isPolling || !bluetoothManager.isConnected) break

                    if (rpmRx.isNotEmpty() && !rpmRx.contains("ERROR")) {
                        runOnUiThread { parseRpm(rpmRx) }

                        // Manteniamo il timeout lungo finché la risposta contiene SEARCHING...
                        if (!rpmRx.contains("SEARCHING", ignoreCase = true)) {
                            isFirstIteration = false
                        } else {
                            // Se la risposta ha impiegato tempo per agganciarsi, diamo una pausa di respiro all'ELM
                            Thread.sleep(300)
                        }
                    }
                    Thread.sleep(80)

                    // 2. Temp. Refrigerante (0105)
                    logToConsole("[TX] -> 0105")
                    val tempRx = bluetoothManager.sendCommandAndAwaitPrompt("0105", 1200L)
                    logToConsole("[RX] <- $tempRx")
                    if (!isPolling || !bluetoothManager.isConnected) break
                    if (tempRx.isNotEmpty() && !tempRx.contains("ERROR")) {
                        runOnUiThread { parseTemp(tempRx) }
                    }
                    Thread.sleep(150)

                    // 3. Posizione Farfalla (0111)
                    logToConsole("[TX] -> 0111")
                    val throttleRx = bluetoothManager.sendCommandAndAwaitPrompt("0111", 1200L)
                    logToConsole("[RX] <- $throttleRx")
                    if (!isPolling || !bluetoothManager.isConnected) break
                    if (throttleRx.isNotEmpty() && !throttleRx.contains("ERROR")) {
                        runOnUiThread { parseThrottle(throttleRx) }
                    }
                    Thread.sleep(150)

                    // 4. Tensione Batteria (AT RV)
                    logToConsole("[TX] -> AT RV")
                    val voltRx = bluetoothManager.sendCommandAndAwaitPrompt("AT RV", 1000L)
                    logToConsole("[RX] <- $voltRx")
                    if (!isPolling || !bluetoothManager.isConnected) break
                    if (voltRx.isNotEmpty() && !voltRx.contains("ERROR")) {
                        runOnUiThread { parseVoltage(voltRx) }
                    }
                    Thread.sleep(200)

                } catch (e: Exception) {
                    logToConsole("[ERRORE LOOP] Eccezione nel ciclo live: ${e.localizedMessage}")
                    e.printStackTrace()
                    break
                }
            }
            logToConsole("[LOOP] Ciclo di telemetria terminato.")
        }
    }

    private fun parseRpm(raw: String) {
        val clean = raw.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "").uppercase()
        if (clean.contains("410C")) {
            val idx = clean.indexOf("410C") + 4
            if (idx + 4 <= clean.length) {
                val a = clean.substring(idx, idx + 2).toIntOrNull(16) ?: 0
                val b = clean.substring(idx + 2, idx + 4).toIntOrNull(16) ?: 0
                val rpm = ((a * 256) + b) / 4
                tvRpmValue.text = "$rpm RPM"
            }
        }
    }

    private fun parseTemp(raw: String) {
        val clean = raw.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "").uppercase()
        if (clean.contains("4105")) {
            val idx = clean.indexOf("4105") + 4
            if (idx + 2 <= clean.length) {
                val temp = (clean.substring(idx, idx + 2).toIntOrNull(16) ?: 0) - 40
                tvTempValue.text = "$temp °C"
            }
        }
    }

    private fun parseThrottle(raw: String) {
        val clean = raw.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "").uppercase()
        if (clean.contains("4111")) {
            val idx = clean.indexOf("4111") + 4
            if (idx + 2 <= clean.length) {
                val a = clean.substring(idx, idx + 2).toIntOrNull(16) ?: 0
                val pct = (a * 100) / 255
                tvThrottleValue.text = "$pct %"
            }
        }
    }

    private fun parseVoltage(raw: String) {
        val clean = raw.trim().replace(">", "")
        if (clean.endsWith("V", ignoreCase = true) || clean.contains(".")) {
            tvVoltageValue.text = clean
        }
    }

    private fun parseDtcResponse(rawRx: String) {
        val clean = rawRx.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "").uppercase()

        if (clean.contains("NODATA") || clean.contains("ERROR") || clean.isEmpty()) {
            tvDtcList.text = "Nessun errore memorizzato nella DME."
            return
        }

        val startIndex = clean.indexOf("43")
        if (startIndex == -1 || clean.length < startIndex + 4) {
            tvDtcList.text = "Nessun errore rilevato o risposta non valida."
            return
        }

        val dtcBytesHex = clean.substring(startIndex + 2)
        val dtcList = mutableListOf<String>()

        var i = 0
        if (dtcBytesHex.length % 4 != 0 && dtcBytesHex.length >= 2) {
            i = 2
        }

        while (i + 4 <= dtcBytesHex.length) {
            val hex4 = dtcBytesHex.substring(i, i + 4)
            if (hex4 != "0000") {
                val formattedCode = convertHexToObd2Dtc(hex4)
                val description = getDtcDescription(formattedCode)
                dtcList.add("• $formattedCode - $description")
            }
            i += 4
        }

        if (dtcList.isEmpty()) {
            tvDtcList.text = "Nessun codice errore attivo trovato (0 DTC)."
        } else {
            tvDtcList.text = dtcList.joinToString("\n")
        }
    }

    private fun convertHexToObd2Dtc(hex4: String): String {
        val firstByte = hex4.substring(0, 2).toIntOrNull(16) ?: 0
        val secondByteHex = hex4.substring(2, 4)

        val typeChar = when ((firstByte and 0xC0) shr 6) {
            0 -> "P"
            1 -> "C"
            2 -> "B"
            3 -> "U"
            else -> "P"
        }

        val digit1 = (firstByte and 0x30) shr 4
        val digit2 = firstByte and 0x0F

        return "$typeChar$digit1$digit2$secondByteHex"
    }

    private fun getDtcDescription(code: String): String {
        return when (code.uppercase()) {
            "P0103" -> "Flussometro (MAF) - Segnale alto"
            "P0117" -> "Sensore Temp. Refrigerante - Segnale basso"
            "P0300" -> "Mancate accensioni cilindri casuali"
            "P0301" -> "Mancata accensione Cilindro 1"
            "P0302" -> "Mancata accensione Cilindro 2"
            "P0303" -> "Mancata accensione Cilindro 3"
            "P0304" -> "Mancata accensione Cilindro 4"
            "P0340" -> "Sensore Camme Aspirazione"
            "P0365" -> "Sensore Camme Scarico"
            "P1014" -> "Valvetronic Eccentrico - Errore Posizione"
            "P1030" -> "Valvetronic Guida - Movimento rigido"
            "P1056" -> "Valvetronic Motorino - Tensione alimentazione"
            "P0171" -> "Miscela magra (Banca 1)"
            else -> "Guasto generico motore / Powertrain"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSession()
    }
}