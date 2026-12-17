# <img src="installer/icon-256.png" width="48" align="top"> ISO 226 Loudness EQ

System-wide ISO 226:2003 (Fletcher-Munson) loudness compensation for Windows 11, with a listening-level slider (10-120 dB SPL).
**Also for Android:** loudness, a headphone virtualiser and a music player, see [Android apps](#android-apps) below.

A single exe (`ISO226Loudness.exe`) embeds a Windows Audio Processing Object (APO) DLL, installs it, and attaches it to the playback devices you tick.

**Download: [bin/ISO226Loudness-Setup-v30.exe](bin/ISO226Loudness-Setup-v30.exe)** (installer: Program Files, Start menu,
uninstall from Settings ▸ Apps, which also detaches the filter), or the portable [bin/ISO226Loudness_v30.exe](bin/ISO226Loudness_v30.exe).
Open it, tick your devices and press Attach. **[User manual (PDF)](docs/ISO226_Loudness_User_Manual.pdf)**. v30 (2026-12-17): **Vocal enhancement** with an amount slider, under Pre-gain: voices (the centre channel, or the middle between left and right) are lifted and the rest is turned down under them while someone speaks or sings, as in Surround Player; off by default, 0% does nothing. v29 (2026-12-15): scrolling a small window no longer leaves squashed, half-drawn lines (the controls are now moved without copying their old pixels and all redrawn). v28 (2026-12-15): a **Pre-gain (headroom)** slider, 0 to -12 dB: the sound is turned down before Vinyl and the loudness filters, so their boosts have room and the limiter rarely has to squeeze loud passages (the Windows volume comes after the filter, so it can't do this). v27 (2026-12-14): the window resizes to any size; when it's smaller than the controls, scroll bars appear and the mouse wheel scrolls it (Shift + wheel sideways). v26 (2026-12-14): an **Open the user manual** button on the About tab (the installed copy, else this one on GitHub). v25 (2026-12-14): the Vinyl mid dip (3.2 kHz) scales like the top-end cut (its old full -1 dB only at 300 %) and never sinks below the curve's lowest point at 6-7 kHz (at 300 %: about -0.5 dB at 3.2 kHz, -1.3 dB at 10 kHz, -2.3 dB at 15 kHz). v24 (2026-12-14): the Vinyl top-end cut (10 kHz shelf) now reaches its old full -2.5 dB only at 300 % Vinyl amount and scales down below that (-0.8 dB at 100 %); the 200 Hz lift, 3.2 kHz dip and stereo narrowing are unchanged. v23 (2026-12-14): a stronger **Vinyl feel** on demand: Vinyl amount and Warmth go to 300 % (100 % is the old sound; Warmth adds a little 3rd harmonic), and two new sliders, off by default: **Surface noise** (hiss, ticks and pops, -50 dBFS hiss at 100 %, only while audio plays) and **Wow & flutter** (up to about 0.3 % pitch drift, 2 ms of delay while on). v22 (2026-12-14): **Hold** no longer dips just above 12.5 kHz (was up to 0.7 dB, now within 0.2 dB), and **continue the slope** follows its line within 0.5 dB at every sample rate (v21 could fall up to 3 dB short at 96 kHz, and with some settings was badly off) and never climbs past its cap above 20 kHz. Four extra bands above 12.5 kHz (shelves at 13 and 17.5 kHz, peaks at 15 and 17 kHz), three more at 88.2 kHz and up. v21 (2026-12-14): the treble above 12.5 kHz is now a drop-down with a third choice, **continue the slope, up to the bass boost**: the 10 to 12.5 kHz rise carried on at the same dB per octave, capped at the bass boost (20 Hz gain) for the same level and at Max boost / cut (two high shelves fitted with the other bands; within 0.4 dB of the target). v20 (2026-12-14): an About tab showing the version number (it was in a v19 build from another session that never reached GitHub). v19 (2026-12-14): new option **Follow Windows volume**: the Listening level slider becomes the level at full volume, and turning Windows down adds loudness correction (and lets the limiter relax) by the same number of dB. v18 (2026-12-13): no dots on the graph, just the filter line. v17 (2026-12-13): the graph draws the loudness filter as built, from 20 Hz to 20 kHz (the ISO 226 standard ends at 12.5 kHz; above that the filter fades to flat). New option **Hold the treble boost above 12.5 kHz** adds a high shelf, fitted with the other bands, that keeps the 12.5 kHz gain up to 20 kHz (within about 0.5 dB; off by default). v16 (2026-12-13): optional **Vinyl feel** stage, run before the loudness filters: mono bass below an adjustable frequency (side-channel Linkwitz-Riley high-pass, as a cutting lathe's elliptical EQ does), 25 Hz rumble filter, cartridge-like crosstalk (about -26 dB, worse at high frequencies), +1 dB at 200 Hz / -1 dB at 3.2 kHz / -2.5 dB shelf from 10 kHz, and level-dependent 2nd-harmonic warmth (band-limited, so no aliasing). Off by default; tick it and use the Vinyl amount, Mono bass and Warmth sliders. v15 (2026-12-13): the program no longer asks for administrator rights every time it opens; Windows asks only for Attach and Uninstall (the buttons with the shield), and moving the sliders never asks. v14 (2026-11-30): with *Keep overall level* on, peaks that the boost pushes past full scale are now turned down by a limiter (-1 dBFS, all channels together) instead of being clipped, which distorted loud music with a big bass boost. v13 (2026-11-29): the filter now follows the ISO 226 curve smoothly between its 29 frequencies
(within 0.3 dB; v12 dipped up to 2.8 dB in the bass between bands). Installing v15 over an earlier version updates an attached driver by itself.

## Android apps

Four apps for Android 10 or later, no root needed. Their source, APKs and manuals live on the
[`android` branch](https://github.com/willpaulsmith-maker/iso226-loudness-eq/tree/android).

| App | What it does | Download | User manual |
|---|---|---|---|
| **ISO 226 Loudness** | The same loudness compensation, system-wide, through Android's own equaliser: follows the volume buttons or a fixed level, the treble choice above 12.5 kHz, a Vinyl tone. | [APK](https://github.com/willpaulsmith-maker/iso226-loudness-eq/raw/android/bin/ISO226Loudness-Android.apk) | [PDF](https://github.com/willpaulsmith-maker/iso226-loudness-eq/raw/android/docs/ISO226_Loudness_Android_Manual.pdf) · [web](https://github.com/willpaulsmith-maker/iso226-loudness-eq/blob/android/docs/ISO226_Loudness_Android_Manual.md) |
| **ISO 226 Loudness Car** | The same app for Android Auto: the filter follows each music app into the car, with a fixed listening level while driving. Installs beside the standard one. | [APK](https://github.com/willpaulsmith-maker/iso226-loudness-eq/raw/android/bin/ISO226Loudness-Android-Car.apk) | the same manual, *Car edition* chapter |
| **Headphone Virtualiser** | Headphones sound like loudspeakers in a room, for any app: a modelled room (small, medium, large) or a measured one (full BRIR convolution, built in or your own HeSuVi / Impulcifer file), stereo, 5.1 and 7.1, with bass, loudness and the full Vinyl feel. | [APK](https://github.com/willpaulsmith-maker/iso226-loudness-eq/raw/android/bin/HeadphoneVirtualiser-Android.apk) | [PDF](https://github.com/willpaulsmith-maker/iso226-loudness-eq/raw/android/docs/Headphone_Virtualiser_Manual.pdf) · [web](https://github.com/willpaulsmith-maker/iso226-loudness-eq/blob/android/docs/Headphone_Virtualiser_Manual.md) |
| **ISO 226 Player** | A music player (FLAC, MP3, M4A, WAV, Ogg, Opus, and with its built-in FFmpeg DSD, APE, WavPack, TrueHD, DTS and more) with album art, the Headphone Virtualiser's rooms, loudness and Vinyl feel. | [APK](https://github.com/willpaulsmith-maker/iso226-loudness-eq/raw/android/bin/ISO226Player-Android.apk) | [PDF](https://github.com/willpaulsmith-maker/iso226-loudness-eq/raw/android/docs/ISO226_Player_Manual.pdf) · [web](https://github.com/willpaulsmith-maker/iso226-loudness-eq/blob/android/docs/ISO226_Player_Manual.md) |

Allow installing from your browser or file manager when Android asks. To update an app, uninstall the old version
first (the builds aren't signed with a fixed key yet).

## Layout
- `apo/vinyl_dsp.h` - vinyl feel stage (v16)
- `apo/iso226_dsp.h` - DSP core (ISO 226 gains, 29-band peaking biquad least-squares fit (Q 2.15), headroom / keep-level soft clip)
- `apo/iso226_apo.cpp` - the APO COM DLL (aggregation, registry-driven live settings, log to `C:\ProgramData\ISO226APO\apo.log`)
- `apo/iso226_setup.cpp` - Win32 installer/controller GUI (embeds the DLL as resource 101)
- `apo/sdk_shim/` - stub `audioenginebaseapo.h` for mingw builds
- `docs/` - user manual (PDF) and the script that generates it
- `legacy/` - original Python controller and older build scripts

## Build (Linux/WSL, mingw-w64)
```
cd apo && bash build_setup.sh     # produces ISO226Loudness.exe
sh installer/build_installer.sh 18   # produces bin/ISO226Loudness-Setup-v18.exe (needs nsis)
```

## Troubleshooting notes
- If nothing is processed on a device, untick **Disable all sound effects** (mmsys.cpl > device > Enhancements). Windows then skips all effects (`FxProperties {1da5d803-d492-4edd-8c23-e0c0ffee7f0e},5 = 1`).
- `C:\ProgramData\ISO226APO\status.txt` reports driver presence/loadability, settings and device effect entries.
- Unsigned APO requires `DisableProtectedAudioDG=1` (set by Attach, restored by Uninstall).
- Exclusive-mode / ASIO / bitstream playback bypasses system effects.
