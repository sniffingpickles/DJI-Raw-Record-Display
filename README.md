# Loop Live for DJI Osmo Action 4

Watch **1080p60** video from an Action 4 on an Android phone. Loop Live follows the video file while the camera writes it, displays the picture locally, and encodes a second copy as H.264. Expect a few seconds of delay.

**[Download Loop Live 0.2 for Android](https://github.com/sniffingpickles/DJI-Raw-Record-Display/releases/download/v0.2/LoopLive-0.2.apk)** · [Release notes and checksum](https://github.com/sniffingpickles/DJI-Raw-Record-Display/releases/tag/v0.2) · [Report a test](https://github.com/sniffingpickles/DJI-Raw-Record-Display/issues/new?template=test-report.yml)

> **Start display starts a real camera recording.** Video and any enabled camera audio go to microSD. In five-minute loop mode, the camera replaces the oldest footage in the current session. The display and optional USB output are video only.

This experimental, unofficial app works locally over the camera’s Wi-Fi. It does not install a UVC webcam, broadcast to a streaming service, or change camera firmware. “Raw” in the repository name refers to reading the recording directly. The video on the card is compressed HEVC.

## Minimum requirements

| Item | What you need |
| --- | --- |
| Camera | **DJI Osmo Action 4** (AC203) in regular Video mode. Set **1080p60**, HEVC Main 10 (10-bit) and a **5 min** loop. Other models and video profiles are unverified. |
| Phone | **Android 13 or newer** (API 33+), Bluetooth LE, Wi-Fi and Nearby devices permission. The phone must decode 1080p60 HEVC Main 10 and encode 1080p60 H.264 at the same time. Hardware codecs are recommended. |
| microSD | A card fast enough for the selected mode, **at least 2 GB free**, default DJI folder and file names, and a recent numbered DJI video. Leave more space for repeated tests. |
| Connection | A stable, close-range camera Wi-Fi link that keeps up with the original HEVC file. Try 5 GHz if available. No router, PC, internet connection or USB cable is required for the phone display. |

The reference setup is a Galaxy S23 Ultra and an Action 4 with main module version `10.00.26.19`. Android version alone cannot guarantee smooth playback. The camera needs to serve its current file while recording. This can vary by firmware.

## First run

1. Download the **APK** above on your phone. Open it and follow Android’s installation prompts. Only install a build you trust. The optional SHA-256 file is on the release page.
2. Check the camera settings above. On a blank card, shoot a short regular video and stop it first. Match the camera’s clock to the phone or enter the difference in **Settings → Display → Clock offset**.
3. Close DJI Mimo, turn on Bluetooth and Wi-Fi, and keep one Action 4 awake nearby. Open **Loop Live** and tap **Connect camera**. Allow Nearby devices, confirm pairing on the camera if asked, and accept Android’s request to join the camera network. Internet access on that network is unnecessary.
4. **Allow 20–40 seconds** for connection. First-time approvals can take a couple of minutes. The app shows the current step and elapsed time. If loop mode is off, changing it needs your confirmation and stays in effect after disconnecting. Connecting alone does not start capture.
5. At **Ready to display**, tap **Start display**. Allow **5–10 seconds** for the first picture. Keep the app open. There is no session timer limit.
6. Tap **Stop display** and wait for the camera to finish. Check its record indicator after a lost connection or app crash. Stop it manually if needed. Leaving the app also requests a stop and drops the buffered tail.

**Before using the camera for other footage**, check the loop setting. Turn it off on the camera if you need to retain an entire recording. Earlier stopped sessions can still consume space. Loop Live never formats the card or deletes prior sessions.

## Settings

Open **Settings** while disconnected. Tap **Save** to apply changes to the next connection. **Restore defaults** resets the form, including the clock offset. **Cancel** discards unsaved edits.

| Setting | Default | When to change it |
| --- | --- | --- |
| Startup buffer | **4.3 s** | Try 2.8 s for less delay or 5.5 s if video pauses between clips. The camera also needs time to expose the first frames. |
| H.264 output | **8 Mbps** | Choose 4, 6, 8 or 12 Mbps. This changes the phone’s encoder target. It cannot reduce incoming camera traffic. |
| Clock offset | **0 seconds** | Enter camera time minus phone time. Use `-30` if the camera is 30 seconds behind. File discovery searches about 13 seconds either side of this value. |
| Learn clock offset | **On** | Refines the estimate after finding the first clip. Turn it off to keep a fixed value. |
| Live stats | **On** | Shows encoder fps, input throughput and current clip. |
| USB monitor | **Off** | Enable only for an authorized computer using the [optional receiver](DEVELOPMENT.md#optional-usb-receiver). |

## Help test other phones

Run for **at least seven minutes** if practical. Watch the picture around each one-minute clip change and beyond the five-minute loop. Then stop, open **Settings → Last test**, and review the results. The fps figure comes from the phone’s encoder. A separate USB receiver can measure how many frames actually arrive and decode.

Use **Copy report** and [open a test report](https://github.com/sniffingpickles/DJI-Raw-Record-Display/issues/new?template=test-report.yml) if you want to share the result. Include what you saw and when. The report includes the phone model, software versions, settings, timing and counters. It omits Wi-Fi details, serial numbers, filenames and footage. It stays on the phone unless you copy and share it. Please keep personal details and raw logs out of public issues.

## Troubleshooting

| Symptom | Try this |
| --- | --- |
| Camera missing or pairing times out | Close Mimo on nearby phones. Wake the camera and confirm the pairing prompt. Check Nearby devices in Android settings. |
| Wi-Fi stalls | Keep the devices close, accept the local network prompt and reconnect. Check that another app is not controlling the camera. |
| Loop file missing | Check the clock offset, default DJI file numbering, a recent video on the card and the five-minute loop. |
| Black picture or codec failure | Confirm HEVC 10-bit at 1080p60. A different camera profile, firmware or phone codec may be incompatible. |
| Drops at clip changes | Try the 5.5 s buffer and improve the wireless link. Stop if the phone or camera is overheating. |
| Stop unconfirmed | Check the camera immediately and stop it manually if the record indicator is active. |

## What has been measured

An earlier S23 Ultra build delivered **26,700 of 26,700** encoded frames to a USB receiver in **445.366 s** across eight camera files. FFmpeg decoded 1920 × 1080 at **59.94 fps** by timestamps and **59.95 fps** by wall time. The estimated video delay was **4.34 s**. Other trials showed a clip-change stall and a Wi-Fi interruption.

Version 0.2 adds the settings, setup guide, startup feedback and local report. The new connection flow reached **Ready to display** on the S23 Ultra. The long video run used the earlier build. Broader phone compatibility and long sessions under load still need testing.

See [building from source, tests and the USB receiver](DEVELOPMENT.md). This project is independent of DJI.
