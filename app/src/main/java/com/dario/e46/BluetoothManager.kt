package com.dario.e46

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileWriter
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class BluetoothManager(
    private val context: Context,
    private val onLogListener: ((String) -> Unit)? = null
) {

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private var socket: BluetoothSocket? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null

    @Volatile
    var isConnected: Boolean = false
        private set

    var isMockMode: Boolean = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val logFile: File by lazy {
        File(context.getExternalFilesDir(null), "e46_diag_log.txt")
    }

    private fun log(message: String) {
        val timeStamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        val formattedMessage = "[$timeStamp] $message"

        onLogListener?.let { listener ->
            mainHandler.post { listener(formattedMessage) }
        }

        writeLogToFile(formattedMessage)
    }

    private fun writeLogToFile(text: String) {
        try {
            val writer = FileWriter(logFile, true)
            writer.append(text).append("\n")
            writer.flush()
            writer.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice?): Boolean {
        if (isMockMode || device == null) {
            isMockMode = true
            isConnected = true
            log("[MOCK] Modalità Simulatore Offline Attiva")
            return true
        }

        return try {
            log("=== INIZIO CONNESSIONE BUS K-LINE (BMW DS2) ===")
            log("Connessione a ${device.name} (${device.address})...")

            close() // Pulizia socket precedenti

            socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket?.connect()
            inputStream = socket?.inputStream
            outputStream = socket?.outputStream
            isConnected = true
            isMockMode = false

            log("Socket Bluetooth Aperto. Inizializzazione ELM327 per DS2/K-Line...")
            val initialized = initElm327ForBmDs2()
            if (initialized) {
                log("ELM327 Pronto: Protocollo ISO 9141-2 configurato")
            } else {
                log("[WARN] Inizializzazione ELM327 parziale o bus non rispondente")
            }
            initialized
        } catch (e: Exception) {
            log("[ERRORE CRITICO CONNESSIONE] ${e.message}")
            close()
            false
        }
    }

    fun sendCommandAndAwaitPrompt(command: String, timeoutMs: Long = 2000): String {
        val cleanCmd = command.trim().uppercase()

        if (isMockMode) {
            return generateMockResponse(cleanCmd)
        }

        if (!isConnected || socket == null) {
            log("[SKIP TX] Impossibile inviare '$cleanCmd': Socket non connesso")
            return "ERROR_NOT_CONNECTED"
        }

        val responseBuffer = StringBuilder()
        val startTime = System.currentTimeMillis()

        try {
            outputStream?.write((cleanCmd + "\r").toByteArray(Charsets.US_ASCII))
            outputStream?.flush()
            log("TX -> $cleanCmd")

            while (System.currentTimeMillis() - startTime < timeoutMs) {
                if (!isConnected) break

                if (inputStream != null && inputStream!!.available() > 0) {
                    val b = inputStream!!.read()
                    if (b == -1) {
                        handleDisconnect("EOF Raggiunto su InputStream")
                        break
                    }
                    val c = b.toChar()
                    if (c == '>') break // Prompt ELM327 trovato
                    responseBuffer.append(c)
                } else {
                    Thread.sleep(15)
                }
            }
        } catch (e: Exception) {
            log("[ERRORE TX/RX] Durante invio '$cleanCmd': ${e.message}")
            handleDisconnect(e.message ?: "Errore I/O")
            return "ERROR_IO"
        }

        val rxResult = responseBuffer.toString().trim()
        if (rxResult.isNotEmpty()) {
            log("RX <- $rxResult")
        } else {
            log("RX <- [TIMEOUT NO RESPONSE]")
        }
        return rxResult
    }

    private fun initElm327ForBmDs2(): Boolean {
        // Sequenza specifica per K-Line BMW E46 a 10400 baud / ISO 9141-2
        val initCommands = listOf(
            "AT Z",       // Reset ELM327
            "ATE0",       // Echo OFF
            "ATL0",       // Linefeed OFF
            "AT H1",      // Header ON (Per vedere indirizzi DS2)
            "AT SP 3",    // Protocollo ISO 9141-2 (5 baud init)
            "AT IB 10",   // Baud rate K-Line standard 10400
            "AT SI",      // Slow Init manuale della linea K
            "AT RV"       // Lettura voltaggio batteria per test
        )

        for (cmd in initCommands) {
            val res = sendCommandAndAwaitPrompt(cmd, 2500)
            if (!isConnected) return false
            Thread.sleep(100)
        }
        return true
    }

    private fun handleDisconnect(reason: String) {
        if (isConnected) {
            log("[DISCONNESSIONE RILEVATA] $reason")
            close()
        }
    }

    private fun generateMockResponse(command: String): String {
        Thread.sleep(50)
        return when (command) {
            "AT Z" -> "ELM327 v1.5"
            "ATE0", "ATL0", "AT H1", "AT SP 3", "AT IB 10", "AT SI" -> "OK"
            "AT RV" -> "14.2V"
            "12040016" -> "12 04 A0 86"
            "12040711" -> "12 06 A7 01 03 03 01 CB" // Mock DS2 DTC Response
            else -> "NO DATA"
        }
    }

    fun close() {
        isConnected = false
        try {
            log("Chiusura Risorse Socket e Stream...")
            inputStream?.close()
            outputStream?.close()
            socket?.close()
        } catch (e: Exception) {
            // Ignora errori di chiusura socket già chiusi
        } finally {
            inputStream = null
            outputStream = null
            socket = null
        }
    }
}