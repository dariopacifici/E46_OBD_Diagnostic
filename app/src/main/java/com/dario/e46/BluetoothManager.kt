package com.dario.e46

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class BluetoothManager {

    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private var socket: BluetoothSocket? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null

    // Flag per attivare il Mock quando sviluppiamo al PC/divano
    var isMockMode: Boolean = false
    private var lastSentCommand: ByteArray? = null

    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice?): Boolean {
        if (isMockMode || device == null) {
            isMockMode = true
            return true
        }

        return try {
            socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
            socket?.connect()
            inputStream = socket?.inputStream
            outputStream = socket?.outputStream
            isMockMode = false

            // Sequenza di inizializzazione ELM327 per K-Line / BMW DS2
            initElm327ForDs2()
            true
        } catch (e: Exception) {
            e.printStackTrace()
            close()
            false
        }
    }

    private fun initElm327ForDs2() {
        // Sequenza comandi AT per configurare l'ELM327 in modalità K-Line passthrough
        val initCommands = listOf(
            "AT Z\r",       // Reset ELM327
            "ATE0\r",       // Echo OFF
            "AT SP 0\r",    // Protocollo Automatico/ISO
            "AT AL\r",      // Allow Long messages (fondamentale per frame DS2)
            "AT IB 10\r"    // Set ISO baud rate a 9600 baud (standard DS2 BMW)
        )

        for (cmd in initCommands) {
            try {
                outputStream?.write(cmd.toByteArray())
                outputStream?.flush()
                Thread.sleep(200) // Piccola pausa per permettere all'ELM di rispondere OK
                val buffer = ByteArray(32)
                inputStream?.read(buffer)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun sendCommand(data: ByteArray) {
        if (isMockMode) {
            // Salva il comando per generare la risposta finta corretta
            lastSentCommand = data.clone()
            return
        }

        try {
            outputStream?.write(data)
            outputStream?.flush()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun readResponse(buffer: ByteArray): Int {
        if (isMockMode) {
            // Simula un piccolo ritardo di trasmissione seriale (50ms)
            Thread.sleep(50)
            return generateMockResponse(lastSentCommand, buffer)
        }

        return try {
            inputStream?.read(buffer) ?: -1
        } catch (e: Exception) {
            e.printStackTrace()
            -1
        }
    }

    /**
     * Risposte simulate per lo sviluppo offline (DME N42 Live Data, DTC e GM5)
     */
    private fun generateMockResponse(command: ByteArray?, buffer: ByteArray): Int {
        if (command == null) return -1

        val cmdStr = String(command).trim().uppercase()

        when {
            // Risposta ai comandi AT dell'ELM327
            cmdStr.startsWith("AT") -> {
                val response = "OK\r\n>".toByteArray()
                System.arraycopy(response, 0, buffer, 0, response.size)
                return response.size
            }

            // Richiesta DTC Errori DME N42 (es. comando 0x12 0x04 0x0F...)
            command.isNotEmpty() && command[0] == 0x12.toByte() && command.size > 2 && command[2] == 0x0F.toByte() -> {
                // Risposta DS2 simulata con 2 DTC della DME N42
                val mockDtcResponse = byteArrayOf(
                    0x12.toByte(), 0x09.toByte(), 0xA0.toByte(),
                    0x27.toByte(), 0x81.toByte(), // Codice Errore 1: 2781 (Sensore Albero a Camme Aspirazione)
                    0x27.toByte(), 0x2A.toByte(), // Codice Errore 2: 272A (Adattamento Miscela)
                    0x00.toByte()                 // Checksum
                )
                System.arraycopy(mockDtcResponse, 0, buffer, 0, mockDtcResponse.size)
                return mockDtcResponse.size
            }

            // Richiesta Live Data DME N42 (Giri, Temp Refrigerante, Temp Olio TÖNS, Voltaggio)
            command.isNotEmpty() && command[0] == 0x12.toByte() -> {
                val mockDmeResponse = byteArrayOf(
                    0x12.toByte(), 0x09.toByte(), 0xA0.toByte(),
                    0x03.toByte(), 0x20.toByte(), // 800 RPM (0x0320)
                    0x5A.toByte(),                // 90 °C Temp Refrigerante (0x5A = 90)
                    0x5D.toByte(),                // 93 °C Temp Olio TÖNS (0x5D = 93)
                    0x8C.toByte(),                // 14.0 V Batteria (0x8C = 140 -> 14.0 V)
                    0x00.toByte()                 // Checksum
                )
                System.arraycopy(mockDmeResponse, 0, buffer, 0, mockDmeResponse.size)
                return mockDmeResponse.size
            }

            // Risposta Modulo GM5 Body (0x3B o 0x00)
            command.isNotEmpty() && (command[0] == 0x00.toByte() || command[0] == 0x3B.toByte()) -> {
                val mockGm5Response = byteArrayOf(
                    0x3B.toByte(), 0x05.toByte(), 0xA0.toByte(),
                    0x01.toByte(), // Stato: Porta guida aperta
                    0x00.toByte()  // Checksum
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
            inputStream?.close()
            outputStream?.close()
            socket?.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}