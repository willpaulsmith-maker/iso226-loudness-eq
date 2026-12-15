# ISO 226 Player for Android — user manual (version 1.1)

A music player with the Headphone Virtualiser's sound built in: your files, in stereo or 5.1/7.1, through virtual
speakers in a small, medium or large room (or not), with a bass control, ISO 226 loudness compensation that can
adapt to the volume, and the full Vinyl feel. Android 10 or later. No root and no computer setup: the player decodes
the music itself, so nothing needs capturing.

**Download:** [bin/ISO226Player-Android.apk](../bin/ISO226Player-Android.apk). Allow installing from your browser or
file manager when Android asks.

## Formats

Two decoders are built in:

- **FFmpeg** (first by default): FLAC, MP3, M4A/AAC, ALAC, WAV, AIFF, Ogg Vorbis, Opus, and also **DSD** (DSF, DFF; played at
  176.4 kHz), **APE** (Monkey's Audio), **WavPack**, TTA, TAK, Musepack, WMA (including lossless), Dolby Digital / Plus /
  TrueHD, DTS, MPEG-4 ALS, Shorten and more, at full resolution (24-bit stays 24-bit). It also reads tags and cover art
  from files Android can't.
- **Android's own decoders**: whatever your phone decodes (16-bit output).

If the first decoder can't play a file, the other takes over by itself. Sound ▸ Decoder sets which goes first. The
Playing tab shows the format and which decoder is in use, for example "FLAC 24-bit · 96 kHz · 5.1", and a line of
diagnostics (decoded and played time, input and output level) to help if something doesn't play.

## Tabs

- **Playing**: album art, title, artist and album, the format, a seek bar, previous / play-pause / next, and quick
  controls for the virtualiser and the room size. Album art comes from the file itself, else the album's picture in the
  phone's library, else a cover image in the file's folder (cover, folder, front, album or albumart .jpg/.png, else any
  picture there).
- **Library**:
  - **Phone's music**: everything Android's music library knows (allow access the first time).
  - **Open folder…**: pick a folder (SD card, USB drive, Downloads…); every audio file under it, in folder order. The
    app remembers it.
  - Order by album, artist or title; search box; tap a track to play from there to the end of the list.
  - Audio files also open in the player from file managers ("Open with").
- **Sound**:
  - **Headphone virtualiser**: on or off. On: stereo comes from two speakers 30 degrees either side; 5.1 and 7.1 files
    put each channel on its own speaker (centre ahead, surrounds at ±110°, or sides ±90° and backs ±135° for 7.1, the
    LFE to both ears). **Room size** small / medium / large and **Room level** (0 = just the speakers). Off: plain
    stereo, with surround mixed down to stereo. It's for headphones, not speakers.
  - **Bass**: −12 to +12 dB at 100 Hz.
  - **Loudness (ISO 226)**: on or off, and **Adapt to the volume**: on, the listening level follows the volume buttons
    (set the level your headphones play at full volume); off, a fixed listening level. Reference level, strength, max
    boost / cut, extrapolate, keep overall level, and the treble above 12.5 kHz (fade, hold, or continue the slope up to
    the bass boost).
  - **Vinyl feel**: amount (0–300 %), mono bass, warmth, surface noise, wow & flutter.
  - The graph shows loudness + bass (red) and the Vinyl tone (blue). A limiter keeps everything under −1 dBFS.
- **Decoder** (Sound tab, 1.1): FFmpeg first, or Android's first.
- **About**: version, credits, and a button that opens this manual.

## Playback

Music keeps playing in the background, with controls in the notification, on the lock screen and on headset and
Bluetooth buttons. It pauses for calls and other apps' sound, and when headphones are unplugged. Close the player from
the notification's Close button.

The sound settings are the same as the Headphone Virtualiser's, but each app keeps its own.
