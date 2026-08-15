package com.dario.e46

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.cardview.widget.CardView
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var bluetoothManager: BluetoothManager
    private var isPolling = false

    // Viste di layout principali
    private lateinit var tvConnectionStatus: TextView
    private lateinit var layoutConnectionBox: CardView
    private lateinit var layoutDiagnosticPanel: LinearLayout

    // Componenti Powertrain (DME & EGS)
    private lateinit var tvGearValue: TextView
    private lateinit var tvRpmValue: TextView
    private lateinit var tvTempValue: TextView
    private lateinit var tvOilTempValue: TextView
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()

        bluetoothManager = BluetoothManager(this) { logMessage ->
            tvLogConsole.append(logMessage + "\n")
        }

        btnConnect.setOnClickListener {
            startSession(isMock = false)
        }

        btnMockToggle.setOnClickListener {
            startSession(isMock = true)
        }

        btnReadDtc.setOnClickListener {
            thread {
                val dtcRx = bluetoothManager.sendCommandAndAwaitPrompt("03")
                runOnUiThread {
                    parseDtcResponse(dtcRx)
                }
            }
        }

        btnReadGm5.setOnClickListener {
            thread {
                val response = bluetoothManager.sendCommandAndAwaitPrompt("0100") // Placeholder per GM5 su Pin 8
                runOnUiThread {
                    tvGm5Status.text = "Stato GM5 (Pin 8): In attesa di ponte Pin 7-8\nRx: $response"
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

        tvGearValue = findViewById(R.id.tvGearValue)
        tvRpmValue = findViewById(R.id.tvRpmValue)
        tvTempValue = findViewById(R.id.tvTempValue)
        tvOilTempValue = findViewById(R.id.tvOilTempValue)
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

    @SuppressLint("MissingPermission")
    private fun startSession(isMock: Boolean) {
        bluetoothManager.isMockMode = isMock

        thread {
            val deviceToConnect: BluetoothDevice? = if (!isMock) {
                val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
                // Cerca tra i dispositivi accoppiati quello che si chiama "OBDII" o ha quel MAC
                bluetoothAdapter?.bondedDevices?.firstOrNull {
                    it.name?.contains("OBD", ignoreCase = true) == true ||
                            it.address == "00:1D:A5:00:01:69"
                }
            } else {
                null
            }

            // Se non trovi il dispositivo reale e non sei in mock, avvisa l'utente
            if (!isMock && deviceToConnect == null) {
                runOnUiThread {
                    tvConnectionStatus.text = "Errore: Dispositivo OBDII non trovato tra i dispositivi associati!"
                }
                return@thread
            }

            val connected = bluetoothManager.connectToDevice(deviceToConnect)

            runOnUiThread {
                if (connected) {
                    tvConnectionStatus.text = if (isMock) "Connesso (Modalità Simulatore)" else "Connesso a OBDII Bluetooth"
                    layoutConnectionBox.visibility = View.GONE
                    layoutDiagnosticPanel.visibility = View.VISIBLE
                    isPolling = true
                    startLiveMonitoringLoop()
                } else {
                    tvConnectionStatus.text = "Connessione fallita. Riprova."
                }
            }
        }
    }

    private fun stopSession() {
        isPolling = false
        bluetoothManager.close()
        layoutDiagnosticPanel.visibility = View.GONE
        layoutConnectionBox.visibility = View.VISIBLE
        tvConnectionStatus.text = "Disconnesso"
    }

    private fun startLiveMonitoringLoop() {
        thread {
            while (isPolling) {
                // 1. Lettura Giri Motore (RPM)
                val rpmRx = bluetoothManager.sendCommandAndAwaitPrompt("010C")
                runOnUiThread { parseRpm(rpmRx) }
                Thread.sleep(80)

                // 2. Lettura Temp. Refrigerante
                val tempRx = bluetoothManager.sendCommandAndAwaitPrompt("0105")
                runOnUiThread { parseTemp(tempRx) }
                Thread.sleep(80)

                // 3. Lettura Temp. Olio (TÖNS)
                val oilRx = bluetoothManager.sendCommandAndAwaitPrompt("015C")
                runOnUiThread { parseOilTemp(oilRx) }
                Thread.sleep(80)

                // 4. Lettura Tensione Batteria
                val voltRx = bluetoothManager.sendCommandAndAwaitPrompt("AT RV")
                runOnUiThread { parseVoltage(voltRx) }
                Thread.sleep(80)

                // 5. Lettura Marcia Cambio ZF5
                val gearRx = bluetoothManager.sendCommandAndAwaitPrompt("01A4")
                runOnUiThread { parseGear(gearRx) }
                Thread.sleep(200)
            }
        }
    }

    private fun parseRpm(raw: String) {
        val clean = raw.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "")
        if (clean.contains("410C") && clean.length >= 8) {
            val idx = clean.indexOf("410C") + 4
            if (idx + 4 <= clean.length) {
                val a = clean.substring(idx, idx + 2).toIntOrNull(16) ?: 0
                val b = clean.substring(idx + 2, idx + 4).toIntOrNull(16) ?: 0
                val rpm = ((a * 256) + b) / 4
                tvRpmValue.text = rpm.toString()
            }
        }
    }

    private fun parseTemp(raw: String) {
        val clean = raw.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "")
        if (clean.contains("4105") && clean.length >= 6) {
            val idx = clean.indexOf("4105") + 4
            if (idx + 2 <= clean.length) {
                val temp = (clean.substring(idx, idx + 2).toIntOrNull(16) ?: 0) - 40
                tvTempValue.text = "$temp °C"
            }
        }
    }

    private fun parseOilTemp(raw: String) {
        val clean = raw.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "")
        if (clean.contains("415C") && clean.length >= 6) {
            val idx = clean.indexOf("415C") + 4
            if (idx + 2 <= clean.length) {
                val temp = (clean.substring(idx, idx + 2).toIntOrNull(16) ?: 0) - 40
                tvOilTempValue.text = "$temp °C"
            }
        }
    }

    private fun parseVoltage(raw: String) {
        val clean = raw.trim().replace(">", "")
        if (clean.endsWith("V", ignoreCase = true)) {
            tvVoltageValue.text = clean
        }
    }

    private fun parseGear(raw: String) {
        val clean = raw.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "")
        if (clean.contains("41A4") && clean.length >= 6) {
            val idx = clean.indexOf("41A4") + 4
            val code = clean.substring(idx, idx + 2).toIntOrNull(16) ?: 0
            tvGearValue.text = when (code) {
                0 -> "P"
                1 -> "R"
                2 -> "N"
                3 -> "D"
                4 -> "4"
                5 -> "3"
                6 -> "2"
                else -> "P"
            }
        }
    }

    /**
     * Decodifica la risposta esadecimale del Service 03 (DTC)
     */
    private fun parseDtcResponse(rawRx: String) {
        val clean = rawRx.replace(" ", "").replace("\r", "").replace("\n", "").replace(">", "").uppercase()

        if (clean.contains("NODATA") || clean.contains("ERROR") || clean.isEmpty()) {
            tvDtcList.text = "Nessun errore presente in memoria DME."
            return
        }

        val startIndex = clean.indexOf("43")
        if (startIndex == -1 || clean.length < startIndex + 4) {
            tvDtcList.text = "Risposta DTC non valida: $rawRx"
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
            tvDtcList.text = "Nessun errore attivo rilevato (0 DTC)."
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
            "P0103" -> "Flussometro (MAF) - Segnale troppo alto / Cortocircuito"
            "P0117" -> "Sensore Temp. Refrigerante - Segnale troppo basso"
            "P0300" -> "Mancate accensioni cilindri multipli / casuali"
            "P0301" -> "Mancata accensione Cilindro 1"
            "P0302" -> "Mancata accensione Cilindro 2"
            "P0303" -> "Mancata accensione Cilindro 3"
            "P0304" -> "Mancata accensione Cilindro 4"
            "P0340" -> "Sensore Albero a Camme Aspirazione"
            "P0365" -> "Sensore Albero a Camme Scarico"
            "P1014" -> "Valvetronic Eccentrico - Errore Posizione"
            "P1030" -> "Valvetronic Guida - Movimento rigido / bloccato"
            "P1056" -> "Valvetronic Motorino - Tensione di alimentazione"
            "P0171" -> "Miscela troppo magra (Banca 1) - Possibile aspirazione d'aria"
            else -> "Guasto generico motore / Powertrain"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSession()
    }
}