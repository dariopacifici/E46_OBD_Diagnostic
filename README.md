# E46 OBD Diagnostic

App Android di diagnosi per **BMW Serie 3 E46** con motore **N42B20**, che dialoga con l'auto tramite un'interfaccia OBD2 **ELM327 Bluetooth**.
Oltre alla diagnosi del motore permette di **gestire anche la centralina delle luci** e i moduli di carrozzeria collegati alla linea K-Line.

## Funzionalità

- **Telemetria motore (DME N42B20) in tempo reale:** giri motore, temperatura del liquido di raffreddamento, apertura della farfalla e tensione della batteria.
- **Codici di errore (DTC):** lettura dei guasti memorizzati, con conversione nel formato OBD2 standard (P/C/B/U) e descrizione.
- **Centralina luci e moduli di carrozzeria:** dialogo con i moduli sulla K-Line del pin 8 della presa OBD (modulo generale GM5), per controllarne lo stato e gestire la centralina delle luci.
- **Interfacce supportate:** adattatori con il solo pin 7 attivo oppure con i pin 7 e 8 ponticellati; collegamento Bluetooth con riconnessione di riserva (RFCOMM) e chiusura sicura del canale in caso di errore.
- **Modalità simulatore (offline):** risposte simulate dell'auto, per provare l'app senza interfaccia né vettura.
- **Registro delle operazioni:** ogni comando inviato e ogni risposta compaiono nella console dell'app e vengono salvati in `e46_diag_log.txt` nella cartella dell'app.

## Come funziona

- Protocollo **ISO 14230-4 (KWP2000)** sull'ELM327, inizializzato con `ATZ`, `ATE0`, `ATL0`, `ATS0`, `ATSP5`, `ATST32`.
- Richieste OBD2 standard: `010C` giri, `0105` temperatura acqua, `0111` farfalla, `03` codici di errore; `AT RV` per la tensione.
- Calcolo del checksum **DS2** (protocollo diagnostico BMW) e decodifica dei frame della DME in una libreria nativa in C (JNI).

## Requisiti

- Android 8.0 (API 26) o successivo, con Bluetooth.
- Interfaccia OBD2 ELM327 Bluetooth; per i moduli sul pin 8, un'interfaccia con i pin 7 e 8 ponticellati.
- BMW E46 con presa OBD a 16 pin (la diagnosi del motore è pensata per il N42B20).

## Compilazione

Aprire il progetto con **Android Studio** (Kotlin, Gradle con Kotlin DSL, NDK/CMake per la parte nativa) e avviare la configurazione `app` su un dispositivo con Bluetooth. Al primo avvio l'app chiede i permessi Bluetooth e di posizione necessari per la ricerca dell'interfaccia.

## Avvertenze

Progetto amatoriale, senza alcuna garanzia. Inviare comandi alle centraline può modificarne il comportamento: usarlo a proprio rischio, a veicolo fermo e in sicurezza.

## Licenza

Codice liberamente scaricabile e modificabile.
