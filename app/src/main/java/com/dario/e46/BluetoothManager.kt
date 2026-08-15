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

    // Flag per attivare il Mock quando sviluppiamo al PC/divano
    var isMockMode: Boolean = false
    private var lastSentCommand: ByteArray? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    // File di Log nella memoria dello smartphone
    private val logFile: File by lazy {
        File(context.getExternalFilesDir(null), "e46_diag_log.txt")
    }

    private fun log(message: String) {
        val timeStamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date())
        val formattedMessage = "[$timeStamp] $message"

        // 1. Invia al listener UI (Schermo smartphone)
        onLogListener?.let { listener ->
            mainHandler.post { listener(formattedMessage) }
        }

        // 2. Salva nel file di testo su memoria locale
        writeLogToFile(formattedMessage)
    }

    private fun writeLogToFile(text: String) {
        try {
            val writer = FileWriter(logFile, true) // append = true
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
            log("[MOCK] Avviata modalità simulatore offline.")
            return true
        }

        return try {
            log("=== NUOVA SESSIONE DIAGNOSI ===")
            log("Connessione in corso a ${device.name} (${device.address})...")
            socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket?.connect()
            inputStream = socket?.inputStream
            outputStream = socket?.outputStream
            isMockMode = false

            log("Connesso! Inizializzazione ELM327...")
            initElm327ForDs2()
            true
        } catch (e: Exception) {
            log("[ERRORE CONNESSIONE] ${e.message}")
            e.printStackTrace()
            close()
            false
        }
    }

    fun initElm327ForDs2(): Boolean {
        val initCommands = listOf(
            "AT Z\r",       // Reset ELM327
            "ATE0\r",       // Echo OFF
            "ATL0\r",       // Linefeed OFF
            "AT ST 32\r",   // Timeout a 200ms
            "AT SP 3\r",    // Protocollo ISO 9141-2 (K-Line)
            "AT IB 96\r",   // Baud rate K-Line a 9600 baud (DS2)
            "AT AL\r"        // Permette messaggi lunghi (> 7 byte)
        )

        for (cmd in initCommands) {
            sendCommandString(cmd)
            Thread.sleep(100)
        }
        return true
    }

    private fun sendCommandString(cmd: String) {
        if (isMockMode) return
        try {
            outputStream?.write(cmd.toByteArray(Charsets.US_ASCII))
            outputStream?.flush()
            log("TX (ELM CMD): ${cmd.trim()}")
        } catch (e: Exception) {
            log("ERRORE TX ELM: ${e.message}")
        }
    }

    // Invia frame DS2 convertendo i byte in stringa HEX ASCII terminata da \r
    fun sendDs2Frame(bytes: ByteArray) {
        if (isMockMode) return

        try {
            // Converte l'array di byte [0x12, 0x04, 0x00, 0x16] nella stringa "12040016\r"
            val hexString = bytes.joinToString("") { "%02X".format(it) } + "\r"

            outputStream?.write(hexString.toByteArray(Charsets.US_ASCII))
            outputStream?.flush()

            log("TX (ELM HEX): ${hexString.trim()}")
        } catch (e: Exception) {
            log("ERRORE TX: ${e.message}")
        }
    }

    // Lettura e conversione della risposta stringa HEX dell'ELM327 in ByteArray per la NDK/JNI
    fun readDs2Response(buffer: ByteArray): Int {
        if (isMockMode) return 0

        try {
            val rawBuffer = ByteArray(256)
            val bytesRead = inputStream?.read(rawBuffer) ?: 0
            if (bytesRead <= 0) return 0

            val responseString = String(rawBuffer, 0, bytesRead, Charsets.US_ASCII)
                .replace(" ", "")
                .replace("\r", "")
                .replace("\n", "")
                .replace(">", "") // Rimuove il prompt ELM327

            log("RX (ELM ASCII): $responseString")

            // Se l'ELM risponde NO DATA, ERROR o stringa vuota
            if (responseString.isEmpty() || responseString.contains("NODATA") || responseString.contains("ERROR")) {
                return 0
            }

            // Convertiamo la stringa esadecimale (es. "120500...") di nuovo in ByteArray per la JNI
            val cleanHex = responseString.filter { it.isDigit() || it in 'A'..'F' || it in 'a'..'f' }
            var outIndex = 0
            var i = 0
            while (i < cleanHex.length - 1 && outIndex < buffer.size) {
                val byteValue = cleanHex.substring(i, i + 2).toIntOrNull(16)
                if (byteValue != null) {
                    buffer[outIndex] = byteValue.toByte()
                    outIndex++
                }
                i += 2
            }

            return outIndex
        } catch (e: Exception) {
            log("ERRORE RX: ${e.message}")
            return 0
        }
    }

    fun sendCommand(data: ByteArray) {
        if (isMockMode) {
            lastSentCommand = data.clone()
            return
        }

        try {
            val cmdStr = String(data).trim()
            if (cmdStr.startsWith("AT") || cmdStr.startsWith("01")) {
                log("TX: $cmdStr")
            } else {
                log("TX (HEX): ${data.joinToString(" ") { String.format("%02X", it) }}")
            }

            outputStream?.write(data)
            outputStream?.flush()
        } catch (e: Exception) {
            log("[ERRORE TX] ${e.message}")
            e.printStackTrace()
        }
    }

    fun readResponse(buffer: ByteArray): Int {
        if (isMockMode) {
            Thread.sleep(50)
            return generateMockResponse(lastSentCommand, buffer)
        }

        return try {
            val bytesRead = inputStream?.read(buffer) ?: -1
            if (bytesRead > 0) {
                val rxStr = String(buffer, 0, bytesRead).trim().replace(">", "")
                log("RX: $rxStr")
            }
            bytesRead
        } catch (e: Exception) {
            log("[ERRORE RX] ${e.message}")
            e.printStackTrace()
            -1
        }
    }

    private fun generateMockResponse(command: ByteArray?, buffer: ByteArray): Int {
        if (command == null) return -1

        val cmdStr = String(command).trim().uppercase()

        when {
            cmdStr.startsWith("AT") -> {
                val response = "OK\r\n>".toByteArray()
                System.arraycopy(response, 0, buffer, 0, response.size)
                return response.size
            }

            command.isNotEmpty() && command[0] == 0x12.toByte() && command.size > 2 && command[2] == 0x0F.toByte() -> {
                val mockDtcResponse = byteArrayOf(
                    0x12.toByte(), 0x09.toByte(), 0xA0.toByte(),
                    0x27.toByte(), 0x81.toByte(),
                    0x27.toByte(), 0x2A.toByte(),
                    0x00.toByte()
                )
                System.arraycopy(mockDtcResponse, 0, buffer, 0, mockDtcResponse.size)
                return mockDtcResponse.size
            }

            command.isNotEmpty() && command[0] == 0x12.toByte() -> {
                val mockDmeResponse = byteArrayOf(
                    0x12.toByte(), 0x09.toByte(), 0xA0.toByte(),
                    0x03.toByte(), 0x20.toByte(),
                    0x5A.toByte(),
                    0x5D.toByte(),
                    0x8C.toByte(),
                    0x00.toByte()
                )
                System.arraycopy(mockDmeResponse, 0, buffer, 0, mockDmeResponse.size)
                return mockDmeResponse.size
            }

            command.isNotEmpty() && (command[0] == 0x00.toByte() || command[0] == 0x3B.toByte()) -> {
                val mockGm5Response = byteArrayOf(
                    0x3B.toByte(), 0x05.toByte(), 0xA0.toByte(),
                    0x01.toByte(),
                    0x00.toByte()
                )
                System.arraycopy(mockGm5Response, 0, buffer, 0, mockGm5Response.size)
                return mockGm5Response.size
            }

            else -> {
                val dummy = byteArrayOf(0x00.toByte())
                System.arraycopy(dummy, 0, buffer, 0, 1)
                return 1
            }
        }
    }

    fun close() {
        try {
            log("Chiusura connessione Bluetooth...")
            inputStream?.close()
            outputStream?.close()
            socket?.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}