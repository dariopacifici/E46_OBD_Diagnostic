package com.dario.e46

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

class BluetoothManager(
    private val context: Context,
    private val logCallback: (String) -> Unit
) {

    var isMockMode: Boolean = false
    var isConnected: Boolean = false
        private set

    private var bluetoothSocket: BluetoothSocket? = null
    private var inputStream: InputStream? = null
    private var outputStream: OutputStream? = null

    private val MY_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    @SuppressLint("MissingPermission")
    fun connectToDevice(device: BluetoothDevice?): Boolean {
        if (isMockMode) {
            logCallback("[MOCK] Connessione simulatore attiva.")
            isConnected = true
            return true
        }

        if (device == null) {
            logCallback("[ERRORE] Dispositivo Bluetooth nullo.")
            return false
        }

        var socket: BluetoothSocket? = null

        // TENTATIVO 1: Connessione RFCOMM Standard tramite UUID SPP
        try {
            logCallback("Connessione a ${device.name} (${device.address}) [Tentativo 1 Standard SPP]...")
            socket = device.createRfcommSocketToServiceRecord(MY_UUID)
            socket.connect()
            logCallback("Connessione riuscita via SPP Standard!")
        } catch (e1: Exception) {
            logCallback("Tentativo 1 fallito (${e1.localizedMessage}). Avvio fallback su Canale RFCOMM 1...")

            try {
                socket?.close()
            } catch (_: Exception) {}

            // TENTATIVO 2: Fallback su Porta RFCOMM 1 (Reflection) per bypassare errori SDP/read -1
            try {
                val createRfcommMethod = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                socket = createRfcommMethod.invoke(device, 1) as BluetoothSocket
                socket.connect()
                logCallback("Connessione riuscita via Fallback (Canale RFCOMM 1)!")
            } catch (e2: Exception) {
                logCallback("[ERRORE CRITICO] Falliti entrambi i tentativi di connessione: ${e2.localizedMessage}")
                close()
                return false
            }
        }

        // Configurazione Stream di I/O e Init Iniziale Adattatore
        return try {
            bluetoothSocket = socket
            inputStream = socket?.inputStream
            outputStream = socket?.outputStream
            isConnected = true

            initElm327Adapter()
        } catch (e: Exception) {
            logCallback("[ERRORE] Impossibile aprire gli Stream I/O: ${e.localizedMessage}")
            close()
            false
        }
    }

    private fun initElm327Adapter(): Boolean {
        logCallback("[INIT ELM] Inizializzazione protocollo OBD2 BMW (ISO 14230-4)...")

        val initCommands = listOf(
            "ATZ", "ATE0", "ATL0", "ATS0", "ATSP5", "ATST32"
        )

        for (cmd in initCommands) {
            logCallback("[INIT TX] -> $cmd")
            val rx = sendCommandAndAwaitPrompt(cmd, timeoutMs = 2000)
            logCallback("[INIT RX] <- $rx")

            if (rx == "ERROR" || !isConnected) {
                logCallback("[ERRORE INIT] Inizializzazione fallita al comando $cmd")
                close()
                return false
            }
            Thread.sleep(100)
        }

        logCallback("[INIT] Hooking bus K-Line DME...")
        val dummyRx = sendCommandAndAwaitPrompt("0100", timeoutMs = 4000)
        logCallback("[INIT BUS] Aggancio: $dummyRx")

        if (dummyRx == "ERROR" || dummyRx.contains("NO DATA")) {
            logCallback("[ERRORE BUS] Mancato aggancio alla centralina DME")
            close()
            return false
        }

        return true
    }

    @Synchronized
    fun sendCommandAndAwaitPrompt(command: String, timeoutMs: Long = 2000): String {
        if (isMockMode) {
            return simulateMockResponse(command)
        }

        val socket = bluetoothSocket
        val out = outputStream
        val input = inputStream

        if (!isConnected || socket == null || out == null || input == null || !socket.isConnected) {
            logCallback("[ERRORE TX] Socket non connesso o chiuso.")
            return "ERROR"
        }

        return try {
            // Pulizia buffer residuo
            while (input.available() > 0) {
                input.read()
            }

            val fullCommand = "$command\r"
            out.write(fullCommand.toByteArray(Charsets.US_ASCII))
            out.flush()

            val responseBuilder = StringBuilder()
            val startTime = System.currentTimeMillis()

            while ((System.currentTimeMillis() - startTime) < timeoutMs) {
                if (input.available() > 0) {
                    val b = input.read()
                    if (b == -1) break
                    val char = b.toChar()
                    if (char == '>') break
                    responseBuilder.append(char)
                } else {
                    Thread.sleep(15)
                }
            }

            responseBuilder.toString().trim()

        } catch (e: Exception) {
            logCallback("[ERRORE COMM] I/O Exception: ${e.localizedMessage}")
            close() // Pulisce immediatamente le risorse socket/stream anziché impostare solo la flag
            "ERROR"
        }
    }
    private fun simulateMockResponse(command: String): String {
        Thread.sleep(50) // Simula la latenza di trasmissione del bus K-Line
        return when (command.uppercase()) {
            "ATZ" -> "ELM327 v1.5"
            "ATE0", "ATL0", "ATS0", "ATSP0" -> "OK"
            "010C" -> "41 0C 1F 40" // ~2000 RPM
            "0105" -> "41 05 7B"    // ~83 °C
            "0111" -> "41 11 33"    // ~20% Farfalla
            "AT RV" -> "13.8V"
            "03" -> "43 01 03 03 40" // DTC P0300 e P0340
            "0100" -> "41 00 BF 9F B9 90"
            else -> "NO DATA"
        }
    }

    /**
     * Chiude lo stream di I/O, il socket Bluetooth ed effettua il reset dello stato.
     */
    @Synchronized
    fun close() {
        isConnected = false

        try {
            inputStream?.close()
        } catch (e: Exception) {
            logCallback("[CLOSE] Errore durante la chiusura di inputStream: ${e.message}")
        } finally {
            inputStream = null
        }

        try {
            outputStream?.close()
        } catch (e: Exception) {
            logCallback("[CLOSE] Errore durante la chiusura di outputStream: ${e.message}")
        } finally {
            outputStream = null
        }

        try {
            bluetoothSocket?.close()
            logCallback("[CLOSE] Socket Bluetooth chiuso con successo.")
        } catch (e: Exception) {
            logCallback("[CLOSE] Errore durante la chiusura del socket: ${e.message}")
        } finally {
            bluetoothSocket = null
        }
    }
}