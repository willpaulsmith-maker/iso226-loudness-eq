# ISO 226 Player for Android — user manual (version 1.5.1)

A music player with the Headphone Virtualiser's sound built in: your files, in stereo or 5.1/7.1, through virtual
speakers in a small, medium or large room, or in a real measured room (full BRIR convolution), or not at all, with a bass control, ISO 226 loudness compensation that can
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

![Playing](img/android/player-playing.png)
![Library](img/android/player-library.png)
![Sound: the virtualiser](img/android/player-sound.png)

- **Playing**: album art, title, artist and album, the format, a seek bar, previous / play-pause / next, and quick
  controls for the virtualiser, the room model (modelled or measured) and the room size. Album art comes from the file itself, else the album's picture in the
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
    LFE to both ears). **Room level** (0 = just the speakers). Off: plain stereo, with surround mixed down to stereo.
    It's for headphones, not speakers. Two **room models** (see below):
    - **Modelled**: a head model, early reflections and a reverb, in a **small / medium / large** room.
    - **Measured (BRIR)**: full binaural room impulse responses, convolved.
  - **Pre-gain (headroom)** (1.5.1): turns the sound down by up to 12 dB before anything else (vinyl, bass, the room,
    loudness), so their boosts have room and the final −1 dBFS limiter rarely has to squeeze loud passages. Make up the
    level with the volume. 0 dB is off.
  - **Vocal enhancement** (1.6.0): tick it and set **Amount** (0–100 %) to bring voices forward: they are lifted, by up to about
    12 dB at 100 %, and everything else is turned down by up to 14 dB in the same range while someone speaks or sings. It looks
    for the voice in the centre channel (films) and in the middle between left and right (most music), so a snare or a solo
    there comes up too; sound at one side only is left alone. It comes right after the pre-gain. 0 % does nothing.
  - **Stereo upmix** (1.7.0): Off, Music, Movies & TV or Wide, with virtualisation on. It spreads stereo over 5.1 virtual
    speakers, as Surround Player's upmix does (the same presets; our own engine, hp_upmix.c): what is in the middle
    (voices) goes to the centre speaker, the room sound and anything out of phase to the rear pair (with a delay and a
    high-cut), and the rest and the bass stay in the front pair. Music keeps the centre light and the rears gentle; Movies
    & TV puts voices firmly in the centre; Wide opens everything out. Surround content plays as it is. It is also on the Playing
    tab, under the room, while a stereo track plays; the line under the format then says "stereo upmixed to 5.1". Adds about
    43 ms of delay while it runs.
  - **Bass**: −12 to +12 dB at 100 Hz.
  - **Loudness (ISO 226)**: on or off, and **Adapt to the volume**: on, the listening level follows the volume buttons
    (set the level your headphones play at full volume); off, a fixed listening level. Reference level, strength, max
    boost / cut, extrapolate, keep overall level, and the treble above 12.5 kHz (fade, hold, or continue the slope up to
    the bass boost).
  - **Vinyl feel**: amount (0–300 %), mono bass, warmth, surface noise, wow & flutter.
  - The graph shows loudness + bass (red) and the Vinyl tone (blue). A limiter keeps everything under −1 dBFS.
- **Decoder** (Sound tab, 1.1): FFmpeg first, or Android's first.
- **About**: version, credits, and a button that opens this manual.

## The measured room (BRIR) (1.5)

![Room model ▸ Measured](img/android/player-measured.png)

A BRIR (binaural room impulse response) is what a real room and a real head did to the sound of one loudspeaker, at
each ear: the direct sound with the ear's own cues, every reflection and the whole reverb. With **Room model ▸
Measured**, each speaker is convolved with its pair of responses, so you hear that room rather than a model of one.

- **The built-in set** is a living room with seven speakers (front left/right, centre, sides and backs; about 170 ms
  of reverb), recorded with in-ear microphones. It was deconvolved from the demo recordings that come with Impulcifer
  (MIT licence, Jaakko Pasanen), by `player/scripts/make_brir.py`.
- **Your own set:** Sound ▸ **Load a BRIR file…** takes a WAV (16/24/32-bit or float, any sample rate):
  - 14 channels: HeSuVi's layout, as Impulcifer's `hesuvi.wav`;
  - 16 channels: Impulcifer's `hrir.wav`;
  - 4 channels: a stereo pair (FL-left, FL-right, FR-left, FR-right).
  **Use the built-in set** goes back. A measurement of your own ears (Impulcifer, with binaural microphones) gives the
  most convincing result: nobody else's ears sound quite like yours.
- **Speakers**: each channel goes to the set's nearest speaker (5.1's surrounds to the sides; 7.1's sides and backs to
  the sides and backs). A set without a centre makes a phantom centre from the front pair; a stereo-pair set plays
  surround channels from the front pair. The LFE goes to both ears, as with the modelled room.
- **Equalise to flat** (on by default) evens out the set's tone so a centred voice sounds neutral, as the modelled room
  does. Turn it off for your own Impulcifer measurement if it already includes headphone compensation. Either way the
  level is matched, so switching models doesn't jump in loudness.
- **Room level** scales everything after the first 2.5 ms (the direct sound): 0 % leaves just the speakers.
- It delays the sound by about 21 ms (43 ms above 50 kHz), which you won't notice in a music player. It uses more
  processing than the modelled room, most with 5.1/7.1 at 96 kHz, but still a small part of a phone's power.

## More of the Sound tab, and About

![Loudness](img/android/player-loudness.png)
![Vinyl feel](img/android/player-vinyl.png)
![Decoder](img/android/player-decoder.png)
![About](img/android/player-about.png)

## Playback

Music keeps playing in the background, with controls in the notification, on the lock screen and on headset and
Bluetooth buttons. It pauses for calls and other apps' sound, and when headphones are unplugged. Close the player from
the notification's Close button.

The sound settings are the same as the Headphone Virtualiser's, but each app keeps its own.
