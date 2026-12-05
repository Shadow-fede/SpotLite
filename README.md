# 🟢 SpotLite — Standalone Ultra-Low Resource Spotify Client (Java)

> Client Spotify desktop leggero, ad alte prestazioni e completamente standalone riscritto e convertito dal progetto originale in Rust in **Java 17 / 21 / 25**, progettato per avere un **consumo minimo di risorse del PC**, **piena indipendenza dal client Spotify originale** (ricerca brani, gestione playlist, login e controlli in-app) e **sincronizzazione al 100% dell'attività di ascolto per lo Spotify Wrapped**.

---

## ⚡ Caratteristiche Principali

- 🪟 **Interfaccia Grafica Moderna (GUI)** in stile **Spotify Dark Theme**:
  - Scheda **In Riproduzione**: visualizzazione brano, controlli completi, seek slider interattivo, badge di stato Spotify Wrapped in tempo reale, statistiche di sessione e visualizzatore grafico a barre dinamico.
  - Scheda **Playlist**: visualizzazione delle playlist dell'utente con filtro rapido e tabella di tutti i brani inclusi con pulsanti di riproduzione immediata.
  - Scheda **Cerca**: ricerca rapida nel catalogo globale di Spotify (titolo, artista, album) con riproduzione diretta.
  - Scheda **Spotify Wrapped**: dashboard predittiva annuale con conteggio minuti totali, brani scrobbati, streak giornaliero, Top 5 Artisti, Top 5 Brani e cronologia di ascolto dettagliata.
  - Scheda **Impostazioni**: autenticazione browser OAuth 2.0 PKCE in 1 click, configurazione del nome dispositivo e inserimento di un **Client ID personale da sviluppatore** (per risolvere definitivamente l'errore `429 Too Many Requests`).
- 💻 **Interfaccia Interattiva da Terminale (TUI)**: per chi preferisce un consumo ancora più ridotto o l'uso da riga di comando.
- ⚡ **Modalità Headless Daemon**: per l'esecuzione invisibile in background.
- 🛡 **Zero Dipendenze Esterne Obbligatorie**: il core dell'applicazione sfrutta esclusivamente le moderne API standard di Java SE (`java.net.http`, `com.sun.net.httpserver`, `javax.swing`, `javax.sound.sampled`), consentendo la compilazione ed esecuzione immediata con qualunque JDK senza necessità di scaricare librerie terze.

---

## 🐞 Errori del Progetto Originale Rust e Correzioni Effettuate

Durante la conversione da Rust a Java, sono stati analizzati tutti i file sorgente originali e sono stati corretti vari errori e limitazioni importanti presenti nel codice Rust:

1. **Rilevamento GUI su Windows (Bug `DISPLAY` / `WAYLAND_DISPLAY`)**:
   - *Problema originale*: Nel file `src/main.rs`, la selezione automatica della GUI verificava le variabili d'ambiente `DISPLAY` e `WAYLAND_DISPLAY`. Su Windows queste variabili Unix non esistono, quindi l'applicazione avviava erroneamente la modalità terminale (TUI) anche su ambienti desktop Windows con interfaccia grafica disponibile!
   - *Correzione Java*: Implementato il controllo nativo `!GraphicsEnvironment.isHeadless()` e la verifica del sistema operativo: su Windows e desktop grafici la GUI si avvia ora sempre correttamente di default.

2. **Calcolo Errato dello Streak Giornaliero nello Spotify Wrapped**:
   - *Problema originale*: In `src/wrapped.rs`, il commento riportava `"// If yesterday, increment streak; otherwise reset to 1"`, ma il codice eseguiva incondizionatamente `stats.streak_days += 1` ogniqualvolta la data corrente differiva dall'ultima attiva. Se un utente non utilizzava l'app per settimane o mesi, lo streak aumentava comunque anziché azzerarsi a 1!
   - *Correzione Java*: Implementato il calcolo con `ChronoUnit.DAYS.between(lastDate, today)`: se i giorni trascorsi sono esattamente 1 lo streak aumenta, se sono maggiori di 1 lo streak si reimposta a 1 giorno, come nello Spotify Wrapped ufficiale.

3. **Perdita degli Scrobbles Wrapped al Cambio Traccia**:
   - *Problema originale*: In `src/spotify.rs`, la registrazione della traccia nel tracker avveniva unicamente alla ricezione dell'evento `EndOfTrack` o `Stopped`. Se un utente ascoltava un brano per oltre 30 secondi (soglia Wrapped) e poi passava al brano successivo premendo *Next* o selezionando un'altra canzone dalla playlist, la traccia non veniva conteggiata e andava perduta.
   - *Correzione Java*: Durante il cambio traccia (`trackChanged`), il motore verifica se la traccia uscente era idonea (`wrappedEligible`) e non ancora registrata, salvandola tempestivamente nello storico Wrapped prima del passaggio al nuovo brano.

4. **Implementazione PKCE Debole e Falso MD5**:
   - *Problema originale*: In `src/spotify.rs`, la funzione `md5_hash` utilizzava internamente `DefaultHasher` di Rust (che non è MD5) e duplicava i 16 byte per due volte per riempire i 32 byte del verifier, riducendo l'entropia crittografica.
   - *Correzione Java*: Utilizzato `SecureRandom` e `MessageDigest.getInstance("SHA-256")` con codifica Base64 URL-Safe senza padding conforme allo standard ufficiale RFC 7636.

5. **Parsing del Codice OAuth e Errori del Callback**:
   - *Problema originale*: La funzione `extract_code_from_input` cercava banalmente la sottostringa `code=` senza decodifica URL o gestione dei parametri di errore (come `error=access_denied`).
   - *Correzione Java*: Implementato il parsing avanzato tramite `URI`, `URLDecoder` con `StandardCharsets.UTF_8` e gestione degli errori HTTP del server locale.

6. **Encoding URL Manuale Difettoso per Caratteri Speciali e Accenti**:
   - *Problema originale*: La funzione `urlencoding` nel file `search.rs` operava byte per byte rimpiazzando gli spazi con `+`, generando codifiche non valide per caratteri accentati (es. lettere italiane o straniere come "è", "à", "ö").
   - *Correzione Java*: Utilizzato `URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20")`.

---

## 🎧 Come Funziona la Sincronizzazione con Spotify Wrapped

Spotify convalida un ascolto nel tuo storico permanente solo se il brano viene ascoltato per **almeno 30 secondi** (o il 50% per brani brevissimi under 60s).

Il Wrapped di SpotLite usa la stessa regola, contando il **tempo ascoltato davvero**:

- **Salti e pause:** i salti in avanti o indietro (seek) e le pause non contano. Un brano saltato a metà vale solo per i secondi effettivamente ascoltati.
- **Ripetizioni:** un brano riascoltato da capo (anche con "ripeti brano") è un nuovo ascolto.
- **Brani scartati:** i brani interrotti prima dei 30 secondi finiscono nella cronologia come "scartati".
- **Anteprime:** le anteprime audio di 30 secondi non contano.
- **Durata:** su Android l'ascolto viene registrato a 30 secondi e aggiornato a fine brano con la durata reale.
- **Badge:** il badge di stato mostra in tempo reale quanti secondi mancano alla soglia.
- **Dove sono salvati i dati:** SpotLite tiene un elenco degli ascolti su disco (`wrapped_events.jsonl`, in `%APPDATA%\SpotLite` su PC e nella memoria dell'app su Android).

### Wrapped condiviso tra PC e telefono

Con il [SpotLite Wrapped Server](https://github.com/Shadow-fede/SpotLite-Server) (Docker, raggiungibile con Tailscale) PC e telefono si scambiano gli ascolti e mostrano le stesse statistiche:

- **Configurazione:** inserisci indirizzo e codice di abbinamento in *Impostazioni → Wrapped condiviso* (desktop) o *Account → Wrapped condiviso* (Android).
- **Ascolti doppi:** se PC e telefono seguono la stessa riproduzione Spotify Connect e registrano lo stesso ascolto, questo viene contato una sola volta.
- **Senza collegamento:** se il server non è raggiungibile, gli ascolti restano in coda e vengono inviati appena possibile.

---

## 📥 Download (APK Android e JAR Desktop)

Ogni push su GitHub avvia il workflow **Build SpotLite** (`.github/workflows/build.yml`), che produce:

| File | Piattaforma | Requisiti |
|------|-------------|-----------|
| `SpotLite-Android-<versione>.apk` | Android | Android 8.0+ |
| `SpotLite-Desktop-<versione>.jar` | Windows / macOS / Linux | Java 17+ |

Dove trovarli:
- **Releases** del repository: per ogni branch viene pubblicata la pre-release `build-<branch>` (es. `build-feature-redesign-v0.4`), per i tag `v*` una release normale. APK e JAR sono allegati come asset.
- **Actions → run del workflow → Artifacts**: `SpotLite-Android-APK` e `SpotLite-Desktop-JAR`.

> L'APK è firmato con la chiave di debug, a meno che nel repository siano configurati i segreti
> `SPOTLITE_KEYSTORE_BASE64`, `SPOTLITE_KEYSTORE_PASSWORD`, `SPOTLITE_KEY_ALIAS` e `SPOTLITE_KEY_PASSWORD`.
> Se una versione precedente era firmata con un'altra chiave, disinstallala prima di installare la nuova.

---

## 🚀 Compilazione ed Esecuzione

### Prerequisiti
- **JDK 25** per compilare (il daemon Gradle lo richiede); il JAR generato gira su **Java 17 o superiore**.
- Per l'APK: Android SDK (API 37) — `gradlew :app:assembleDebug` oppure Android Studio.

### Compilazione Rapida (con lo script batch incluso)
Fai doppio click su `build.bat` oppure esegui da prompt dei comandi / PowerShell:

```cmd
build.bat
```

Lo script esegue `gradlew fatJar` e copia il risultato in **`SpotLite.jar`** (JAR unico con Log4j e motore audio librespot incluso).

### Esecuzione
Per avviare l'applicazione grafica (GUI):
```cmd
run.bat
```
oppure con PowerShell:
```powershell
.\run.ps1
```
oppure direttamente con il comando Java:
```cmd
java -jar SpotLite.jar
```

---

## 🎛 Opzioni da Riga di Comando

```text
Uso: java -jar SpotLite.jar [OPZIONI]

Opzioni Interfaccia:
  -g, --gui                  Avvia l'Interfaccia Grafica moderna (Swing Spotify Dark)
  -t, --tui                  Avvia l'Interfaccia da Terminale interattiva (TUI)
      --headless             Esegue solo il demone in background senza interfaccia

Opzioni Generali:
  -d, --device-name <NOME>   Nome visibile su Spotify Connect (default: 'SpotLite (Java)')
  -b, --bitrate <96|160|320> Qualità audio Vorbis (default: 320 kbps)
      --reset-credentials    Cancella i token e credenziali salvati in cache
  -h, --help                 Mostra la guida
```

---

## 🔊 Engine di Riproduzione Audio Nativo: librespot-java (320 kbps OGG Vorbis)

SpotLite integra l'engine nativo **`librespot-java`** (versione standalone fat JAR `lib/librespot-player.jar`), consentendo la riproduzione musicale **direttamente dal client Java sui tuoi altoparlanti / cuffie locali** senza bisogno di browser web o dell'applicazione Spotify ufficiale.

### Come Funziona
1. **Ricevitore Spotify Connect Nativo**:
   - All'avvio, la classe `LibrespotEngine` esegue il ricevitore `librespot-java` come demone gestito con configurazione Zeroconf mDNS (`librespot_config.toml`).
   - Il ricevitore si annuncia sulla rete locale e al backend Spotify come dispositivo Connect con nome: `SpotLite (Java Native)`.
2. **Streaming Decodificato ad Alta Fedeltà**:
   - Riceve il flusso audio cifrato di Spotify tramite il cifrario Shannon, lo decodifica (OGG Vorbis fino a **320 kbps**) e lo invia direttamente all'hardware audio di sistema tramite Java Sound (`javax.sound.sampled.SourceDataLine`).
3. **Selezione Automatica e Trasparente**:
   - `SpotifyEngine.ensureActiveDeviceId()` rileva automaticamente il player nativo `SpotLite (Java Native)` come prima scelta per la riproduzione.
   - Quando premi *Riproduci* su un brano o una playlist, la musica risuona immediatamente dalla tua scheda audio.
4. **Architettura Pronta per Porting Android**:
   - Questa implementazione costituisce le fondamenta ideali per il porting su Android: il protocollo Spotify Connect e la decodifica Vorbis di `librespot-java` rimangono identici al 100%, con la sola sostituzione del sink audio da `SourceDataLine` (Java SE desktop) a `android.media.AudioTrack` all'interno di un *Android Foreground Service*.

---

## 🎧 Spotify Connect & Risoluzione Riproduzione (Tasto "Riproduci" e "Riproduci Playlist")

Per riprodurre musica tramite le Web API ufficiali di Spotify, è necessario un **dispositivo Spotify Connect** attivo associato al tuo account:

1. **Rilevamento Automatico dei Dispositivi**:
   - SpotLite interroga in tempo reale l'endpoint `GET /v1/me/player/devices`.
   - Se un dispositivo è attivo (es. Spotify Desktop, smartphone, tablet o Web Player), SpotLite lo seleziona automaticamente come target.
   - Se i dispositivi sono in stato di pausa o standby, SpotLite esegue un risveglio automatico (`transferPlayback` con `play: true`), eliminando il classico errore Spotify `404 NO_ACTIVE_DEVICE`.

2. **Web Connect Player Integrato (`http://127.0.0.1:5588/player`)**:
   - SpotLite include un server HTTP locale con un player basato sullo **Spotify Web Playback SDK** ufficiale con supporto Widevine DRM.
   - Se nessun dispositivo Spotify Connect è aperto, cliccando su *"Riproduci"* o *"Riproduci Playlist"*, SpotLite avvia automaticamente il Web Connect Player nel tuo browser predefinito e sincronizza la riproduzione in-app.

3. **Selettore Dispositivi Rapido**:
   - Nel player fisso in basso è presente il pulsante pill **`🎧 Connect ▾`**: con 1 click puoi visualizzare tutti i dispositivi Connect rilevati, cambiare dispositivo all'istante o aprire il Web Player.

4. **Feedback e Notifiche Toast in-App**:
   - Qualsiasi azione di riproduzione mostra un banner di notifica immediato (verde per successo, giallo per guida dispositivo, rosso per errori di account), mantenendo l'utente costantemente informato.

---

## 🔑 Risoluzione errore "429 Too Many Requests"
Se Spotify restituisce l'errore `429 Too Many Requests`, il Client ID predefinito condiviso ha raggiunto la quota API temporanea.

Per ottenere una quota privata e illimitata:
1. Accedi al [Dashboard Sviluppatori Spotify](https://developer.spotify.com/dashboard).
2. Clicca su **"Create app"**, imposta Redirect URI su:
   `http://127.0.0.1:5588/login`
3. Copia il tuo **Client ID**.
4. In SpotLite (scheda **⚙️ Impostazioni** della GUI), incolla il tuo Client ID e clicca su **Salva Impostazioni**.

---

## 📋 Tracciamento Dettagliato delle Richieste con Log4j 2

SpotLite integra la libreria **Apache Log4j 2** (`log4j-api` e `log4j-core` v2.24.3) per monitorare, diagnosticare e tracciare in tempo reale tutte le richieste e risposte:

### Cosa viene tracciato:
1. **Richieste HTTP a Spotify Web API**:
   - Metodo HTTP (`GET`, `POST`, `PUT`, `DELETE`), endpoint e URI completo.
   - Intestazioni HTTP con **mascheramento automatico e sicuro dei token di autorizzazione** (`Bearer BQ...[MASKED]`) per prevenire leakage di credenziali nei log.
   - Codice di stato HTTP della risposta (es. `200 OK`, `204 No Content`, `400 Bad Request`, `401 Unauthorized`, `403 Forbidden`, `429 Rate Limit`, `5xx Server Error`).
   - Latenza / durata di ogni chiamata in millisecondi (`ms`).
   - Gestione ed estrazione dell'header `Retry-After` in caso di HTTP 429.
   - Retry automatico trasparente su HTTP 401 dopo il rinnovo dell'access token.
2. **Richieste di Autenticazione & Scambio Token**:
   - Chiamate all'endpoint token `https://accounts.spotify.com/api/token` con `grant_type=authorization_code` e `grant_type=refresh_token`.
   - Parametri di payload sensibili (come `code_verifier` e token) protetti nei file di log.
3. **Server HTTP Locale (`127.0.0.1:5588`)**:
   - Richieste in ingresso per il callback di login (`/login`), recupero token (`/current-token`), player Web Connect (`/player`) e registrazione del dispositivo (`/device-ready`).
4. **Comandi del Player & Spotify Connect**:
   - Azioni di avvio brano (`play`), avvio playlist, pausa, ripresa, traccia successiva/precedente, seek e regolazione del volume.
5. **Ciclo di Vita del Background Player**:
   - Avvio del processo Edge/Chrome Widevine, PID associato e chiusura pulita.

### Configurazione Log4j (`src/main/resources/log4j2.xml`):
- **Console Appender**: output formattato con orario, thread, livello e categoria nel terminale.
- **RollingFileAppender**: file persistente con rotazione automatica (max 10 MB per file, fino a 10 backup storici compressi):
  - **Percorso Windows**: `%APPDATA%\SpotLite\logs\spotlite-requests.log`
  - **Percorso fallback / relativo**: `logs/spotlite-requests.log`
- **Pannello GUI**: nella scheda *"Dispositivi Connect"*, oltre alla tabella in tempo reale, è presente il percorso del file di log con il pulsante *"Apri Cartella Log"* per una consultazione immediata.

