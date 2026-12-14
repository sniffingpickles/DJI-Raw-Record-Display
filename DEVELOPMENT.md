# Building and testing Loop Live

## Android build

The build script targets Windows with PowerShell, JDK 17, Android SDK Platform 36 and Build Tools 36.0.0. Put the JDK commands on PATH. The script looks for the SDK in `ANDROID_HOME`, `ANDROID_SDK_ROOT`, then `%LOCALAPPDATA%\Android\Sdk`. Use the `-Sdk` argument for a different location.

```powershell
.\test.ps1
.\build.ps1
```

The first command uses only the JDK. It checks packet parsing and CRCs, buffer and clock options, first-clip discovery across midnight, clock recovery, ambiguous or mismatched files, elapsed timing, frame-rate calculations, split MP4 indexes and 28,800 synthetic HEVC slices across eight files. It does not communicate with a phone or camera.

The second command compiles the Java sources, packages Android resources, converts the classes to DEX, aligns and signs `LoopLive.apk`, and verifies the signature. It uses the installed SDK directly and needs no Gradle download.

Each checkout creates its own development key in `build/debug.jks`. Keep this file private. The public APK and a fresh local build use different certificates. Android needs a matching certificate for an in-place update. Uninstalling an earlier build removes its settings, pairing ID and local report. Finish any active session first.

The package is `dev.oa4.loop`. The build targets API 36 and requires API 33 or newer. To install a local build with one USB-authorized Android phone connected, use `adb -d install -r .\LoopLive.apk`.

## Optional USB receiver

The phone works by itself. The receiver checks the outgoing H.264 bitstream separately and can open a PC window. It needs Python 3.11, Android platform-tools and FFmpeg on PATH. For the window, use an FFmpeg build with SDL output.

1. Authorize USB debugging on one trusted computer. Plug in just the test phone.
2. Before connecting the camera, turn on **Settings → Display → USB monitor** in Loop Live and tap **Save**.
3. Run `USB-preview.cmd` on Windows, or use one of the commands below. The receiver waits for video.
4. Connect the camera and tap **Start display**. On the phone, tap **Stop display** when finished. Closing the PC window leaves the camera running.
5. Disable USB monitoring and USB debugging when finished if you no longer need them.

```powershell
# Display video and measure output.
python -B .\receiver.py --preview

# Or measure without opening a player.
python -B .\receiver.py

# Verify the most recent completed run or pass a path to a saved run.
python -B .\test\receiver_check.py
```

The receiver forwards a temporary ADB port to an Android local socket restricted to the shell UID. The phone waits for a keyframe, then sends timestamped video. A slow reader can be disconnected to protect the display. The receiver decodes with FFmpeg and compares consecutive frame hashes in memory. It writes counts and timing to `run-*.json`. It saves neither video nor frame hashes. Identical frames can occur naturally in still scenes.

## Video path

- [Radio](src/Radio.java) discovers a nearby Action 4 over Bluetooth LE. It pairs using a per-install identifier, checks camera status, and wakes the camera’s Wi-Fi. The optional five-minute loop change requires confirmation.
- [Session](src/Session.java) requests the camera’s local Wi-Fi network. [Link](src/Link.java) binds control traffic to that network, verifies idle Video mode, resolution, frame rate and loop length, and reads recent file entries.
- After **Start display**, [Movie](src/Movie.java) follows the new file over HTTP ranges. The observed loop keeps one timestamp and file number while suffixes advance from `_D_001.MP4` to `_D_002.MP4` and onward. File discovery assumes the default directory structure and numbering.
- [LoopFiles](src/LoopFiles.java) builds candidates around the saved clock difference and the phone’s local time. With clock learning on, it tries phone time first to handle recently synced cameras. When a miss returns a plausible HTTP `Date`, it also tries names near that time. The original search remains available. The app excludes names from the initial listing and checks the HTTP byte range and MP4 header before accepting a file. On a first-file timeout, the app requests a stop. Only a confirmed stop and a single new first segment with the expected folder, number and width can supply a correction. It compares local wall times and accepts differences up to one day. A recording handle can identify the active media, but it carries no filename.
- [Slices](src/Slices.java) looks for a specific HEVC single-slice layout. Its initialization data comes from a completed Action 4 clip. [ClipIndex](src/ClipIndex.java) checks the sample count once a final MP4 index becomes readable. Other encoder layouts may fail.
- [Pipeline](src/Pipeline.java) paces frames at 60000/1001 fps. [Renderer](src/Renderer.java) draws the same decoded texture to the display and the AVC encoder. [Monitor](src/Monitor.java) handles the optional USB output. The configured startup time is a minimum and the pipeline also waits for frames.
- [TestReport](src/TestReport.java) builds the on-device summary. Encoder fps measures elapsed time from the first to the last encoded frame. It cannot tell how many distinct pictures a particular screen or remote receiver displayed.

## Scope and privacy

The phone uses Nearby devices for Bluetooth discovery, pairing and Wi-Fi setup. Android network permissions allow local camera control and HTTP video reads. The app keeps the camera’s network credentials in memory, stores preferences, a random pairing identifier and the latest report locally, and does not upload telemetry.

The camera records to its card. Stop requests are best effort if the connection fails. Check the camera directly if the app cannot confirm a stop. This project has no background streaming, audio extraction or internet publishing feature. Testers should avoid relying on loop mode for footage they need to keep in full.
