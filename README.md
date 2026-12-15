# <img src="installer/icon-256.png" width="48" align="top"> ISO 226 Loudness EQ

System-wide ISO 226:2003 (Fletcher-Munson) loudness compensation for Windows 11, with a listening-level slider (10-120 dB SPL).
A single exe (`ISO226Loudness.exe`) embeds a Windows Audio Processing Object (APO) DLL, installs it, and attaches it to the playback devices you tick.

**Download: [bin/ISO226Loudness-Setup-v18.exe](bin/ISO226Loudness-Setup-v18.exe)** (installer: Program Files, Start menu,
uninstall from Settings ▸ Apps, which also detaches the filter), or the portable [bin/ISO226Loudness_v18.exe](bin/ISO226Loudness_v18.exe).
Open it, tick your devices and press Attach. **[User manual (PDF)](docs/ISO226_Loudness_User_Manual.pdf)**. v18 (2026-12-13): no dots on the graph, just the filter line. v17 (2026-12-13): the graph draws the loudness filter as built, from 20 Hz to 20 kHz (the ISO 226 standard ends at 12.5 kHz; above that the filter fades to flat). New option **Hold the treble boost above 12.5 kHz** adds a high shelf, fitted with the other bands, that keeps the 12.5 kHz gain up to 20 kHz (within about 0.5 dB; off by default). v16 (2026-12-13): optional **Vinyl feel** stage, run before the loudness filters: mono bass below an adjustable frequency (side-channel Linkwitz-Riley high-pass, as a cutting lathe's elliptical EQ does), 25 Hz rumble filter, cartridge-like crosstalk (about -26 dB, worse at high frequencies), +1 dB at 200 Hz / -1 dB at 3.2 kHz / -2.5 dB shelf from 10 kHz, and level-dependent 2nd-harmonic warmth (band-limited, so no aliasing). Off by default; tick it and use the Vinyl amount, Mono bass and Warmth sliders. v15 (2026-12-13): the program no longer asks for administrator rights every time it opens; Windows asks only for Attach and Uninstall (the buttons with the shield), and moving the sliders never asks. v14 (2026-11-30): with *Keep overall level* on, peaks that the boost pushes past full scale are now turned down by a limiter (-1 dBFS, all channels together) instead of being clipped, which distorted loud music with a big bass boost. v13 (2026-11-29): the filter now follows the ISO 226 curve smoothly between its 29 frequencies
(within 0.3 dB; v12 dipped up to 2.8 dB in the bass between bands). Installing v15 over an earlier version updates an attached driver by itself.


## Android
**[bin/ISO226Loudness-Android.apk](bin/ISO226Loudness-Android.apk)** (Android 10+, no root), built from `android/`, and the
**Car edition** **[bin/ISO226Loudness-Android-Car.apk](bin/ISO226Loudness-Android-Car.apk)** (per-app mode, so the filter reaches
Android Auto, and a fixed listening level while in the car);
**[Android manual (PDF)](docs/ISO226_Loudness_Android_Manual.pdf)** ([web](docs/ISO226_Loudness_Android_Manual.md)). 1.2 (2026-12-15): the treble above 12.5 kHz is a choice
(fade, hold, or continue the slope up to the bass boost), Vinyl amount goes to 300 % with the Windows v25 tone, and the
About tab has an Open the user manual button.


## Headphone Virtualiser (Android)
**[bin/HeadphoneVirtualiser-Android.apk](bin/HeadphoneVirtualiser-Android.apk)** (Android 10+, no root; one-time adb
step), built from `headphones/`; **[manual (PDF)](docs/Headphone_Virtualiser_Manual.pdf)** ([web](docs/Headphone_Virtualiser_Manual.md)). Headphones sound like two speakers in a
small, medium or large room, or in a measured room (full BRIR convolution: a built-in set, or your own HeSuVi / Impulcifer
WAV), for any app that allows capture, with a bass control and the loudness and Vinyl feel features. The engine is C
(`headphones/app/src/main/cpp`: `hp_virt.c`, `hp_brir.c` plus Surround Bridge's `pc_loudness.c` unchanged), tested by
`headphones/tests/engine_tests.py` and `brir_tests.py` on every build.


## ISO 226 Player (Android)
**[bin/ISO226Player-Android.apk](bin/ISO226Player-Android.apk)** (Android 10+, no root, no adb), built from `player/`;
**[manual (PDF)](docs/ISO226_Player_Manual.pdf)** ([web](docs/ISO226_Player_Manual.md)). A music player (FLAC, MP3, M4A, WAV, Ogg, Opus, and with FFmpeg DSD, APE, WavPack, TrueHD, DTS, WMA and more; stereo and 5.1/7.1) with album art and
the Headphone Virtualiser's engine built in: virtual speakers in a small, medium or large room, or a measured room (full BRIR
convolution: a built-in set, or your own HeSuVi / Impulcifer WAV), on or off, bass, ISO 226 loudness
(adapting to the volume or fixed) and the Vinyl feel. It compiles the same C engine (`headphones/app/src/main/cpp`).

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
