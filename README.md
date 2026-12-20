# Audio USB

[![CI](https://github.com/ChrystianMSC/audio-usb/actions/workflows/ci.yml/badge.svg)](https://github.com/ChrystianMSC/audio-usb/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)

**English** | [Português](README.pt-BR.md)

Play your Windows PC's audio on an Android phone over the USB cable, with low latency.

- **USB, not Wi-Fi.** Audio travels through `adb reverse`, so it doesn't depend on your network.
- **Two ways to listen.** Use the small native Android app, or just Chrome with nothing to install on the phone.
- **Plays in the background.** The app keeps going with the screen off and mixes with sound from other apps.
- **Adaptive buffer.** It stays as small as the connection allows and corrects clock drift between the two devices.

The app, web page and console messages are in Brazilian Portuguese.

## Requirements

- Windows with [Python](https://www.python.org/downloads/) 3.10 or newer on the `PATH`
- An Android phone (Android 10 or newer for the app) and a USB data cable
- [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) (`adb`)

## Setup

1. **On the phone**, enable *Developer options* (Settings > About phone > tap *Build number* 7 times), then turn on **USB debugging**.
2. **On the PC**, clone the repository:

   ```bat
   git clone https://github.com/ChrystianMSC/audio-usb.git
   cd audio-usb
   ```

3. Download Platform-Tools and extract it so that `audio-usb\platform-tools\adb.exe` exists. If `adb` is already on your `PATH`, skip this step.
4. Optional: [build and install the Android app](#building-the-android-app).

## Usage

1. Connect the phone by USB and accept the debugging prompt the first time.
2. Double-click `iniciar.bat`. The first run creates a Python environment and installs the dependencies.
3. On the phone, tap **Tocar** (Play) in the Audio USB app, which opens by itself if installed. Without the app, open <http://localhost:8765> in Chrome and tap **Tocar**.

To stop, close the `iniciar.bat` window.

### Options

Pass these to `iniciar.bat` (it waits for the phone to be connected first):

| Option | Description |
| --- | --- |
| `--list` | List the audio outputs that can be captured, then exit |
| `--device "name"` | Capture the output whose name contains `name` instead of the default one |
| `--lan` | Also accept browser connections from the local network |

> [!WARNING]
> There is no authentication. With `--lan`, anyone on your network can listen to your PC's audio. Chrome also blocks AudioWorklet on plain HTTP outside `localhost`, so the page won't normally play over Wi-Fi. USB is the recommended mode.

## Building the Android app

No Android Studio or Gradle needed. You need:

- A JDK (17 or newer), found through `JAVA_HOME` or in `%USERPROFILE%\.jdks`
- `build-tools` and `platforms` from the Android SDK, inside `android-sdk\`. With the [command-line tools](https://developer.android.com/studio#command-line-tools-only):

  ```bat
  sdkmanager --sdk_root=android-sdk "build-tools;36.0.0" "platforms;android-36"
  ```

Then build, and install on the connected phone (`--install` uses `platform-tools\adb.exe`):

```bat
python android\build_apk.py --install
```

The result is `AudioUSB.apk`. The first build creates a local signing key, `android\debug.keystore`. Keep it: Android only accepts updates signed with the same key. It is ignored by Git.

## How it works

```mermaid
flowchart LR
    A[Windows audio output] -->|WASAPI loopback| B[server.py]
    B -->|TCP 8766| C[adb reverse over USB]
    B -->|WebSocket 8765| C
    C --> D[Android app]
    C --> E[Chrome page]
```

1. `server.py` captures the default output through WASAPI loopback as 16-bit PCM, in 10 ms packets. It also plays silence on that output, because Windows stops delivering loopback audio when nothing is playing.
2. `adb reverse` makes `localhost` on the phone point to the PC through the cable. The server renews it periodically, so it recovers if the cable is unplugged.
3. The app receives raw PCM over TCP, and the page receives it over WebSocket.
4. A jitter buffer absorbs irregular packet arrival. It resamples by at most 0.5% to follow the difference between the two devices' clocks.

The TCP stream starts with a 12-byte little-endian header: the bytes `AUSB`, the sample rate (int32) and the channel count (int32). Interleaved PCM follows.

## Project structure

```text
audio-usb/
├── iniciar.bat               Launcher: sets up Python and adb, starts the server
├── requirements.txt          Python dependencies
├── server/
│   ├── server.py             Audio capture and streaming
│   └── web/                  Browser player (page and AudioWorklet)
├── android/
│   ├── build_apk.py          Builds, signs and installs the app
│   ├── AndroidManifest.xml
│   ├── src/                  App source (Java)
│   ├── res/                  Icons
│   └── test/                 Jitter buffer simulation
└── .github/workflows/        CI
```

## Tests

The jitter buffer has no Android dependencies, so its simulation runs on any JDK:

```bat
javac -encoding UTF-8 -d android\build\test android\src\com\audiousb\JitterBuffer.java android\test\JitterTest.java
java -cp android\build\test com.audiousb.JitterTest
```

## Troubleshooting

| Problem | Try |
| --- | --- |
| Stuck on "Aguardando o celular" | Check that USB debugging is on, the prompt was accepted, and the cable carries data |
| The app says "Sem conexão com o PC" | Check the cable and that `iniciar.bat` is still running |
| Connected, but no sound | Run `iniciar.bat --list` and choose the right output with `--device` |
| Dropouts in Chrome | Raise **Latência mínima** on the page |

## License

[MIT](LICENSE)
