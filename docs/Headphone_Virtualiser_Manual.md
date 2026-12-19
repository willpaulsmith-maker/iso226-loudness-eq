# Headphone Virtualiser for Android — user manual (version 1.2.3)

Makes headphones sound like a pair of loudspeakers in a room, the way Dolby Headphone does, for what any app
plays: music apps, YouTube, games. It also has a bass control and the loudness features of the ISO 226 Loudness
program (loudness compensation that can follow your volume buttons, the treble choice above 12.5 kHz and the
whole Vinyl feel). Android 10 or later; no root.

**Download:** [bin/HeadphoneVirtualiser-Android.apk](../bin/HeadphoneVirtualiser-Android.apk). Allow installing
from your browser or file manager when Android asks.

## How it works, and the one-time setup

Without root, Android doesn't let an app change the sound of other apps beyond a simple equaliser. So the app
does what RootlessJamesDSP does: it **captures** what the other apps play (Android's playback capture, the
same feature screen recorders use for sound), processes it, plays the result, and **silences each app's own,
unprocessed output** so you hear only the processed sound.

To know which apps are playing (and so which to silence), it needs a permission that only a computer can grant.
Once:

1. On the phone, turn on **Developer options** (Settings ▸ About phone ▸ tap *Build number* seven times), then
   **USB debugging** in Developer options.
2. Install Android's platform tools (adb) on a computer, connect the phone by USB and allow the computer.
3. Run (the app shows these under **Setup**, with a Copy button):

   ```
   adb shell pm grant com.willpaulsmith.hpvirt android.permission.DUMP
   adb shell appops set com.willpaulsmith.hpvirt PROJECT_MEDIA allow
   ```

   The second line is optional: it stops Android asking to share the screen each time you switch on. If it does
   ask, choose **the entire screen**. Only the sound is used; nothing is recorded or kept.

The permission survives restarts; it's lost only if you uninstall the app. You can turn USB debugging off again.

## Settings

![Switching on, and the graph](img/android/hpv-top.png)
![The modelled room](img/android/hpv-modelled.png)
![The measured room (BRIR)](img/android/hpv-measured.png)

- **On**: starts processing (allow audio capture the first time). The status line says which apps are being
  processed and which play **unprocessed** because they don't allow capture (Spotify and Chrome, for example);
  those keep playing as they always did. It also shows the block size and counts any dropouts.
- **Block size** (1.2.2): how much sound is processed at a time: **10 ms** (the least delay), **20 ms**
  (recommended, the default) or **40 ms** (if you still hear dropouts). Bigger blocks keep the sound going when the
  phone is briefly busy, at the cost of a little more delay (about three blocks in all). A change takes effect at
  once.
- **Clock correction** (1.3.1): the capture runs on the phone's clock and the headphones on their own, and the two
  never agree exactly (Bluetooth least of all). Before 1.3.1 that slowly emptied the output buffer, giving a dropout
  every few minutes whatever the block size. Now the output is resampled by a tiny amount (well under 0.1 %,
  inaudible) to keep the buffer steady, and the status line shows the correction, for example "clock corrected
  +42 ppm". Since 1.3.2 it learns the buffer's normal level in the first 8 seconds after switching on
  (before that the correction shows nothing), because some phones and outputs hold extra sound after the app's
  buffer; 1.3.1 mistook that for drift and sat at -3000 ppm. A steady few tens of ppm is normal, a few hundred with
  Bluetooth.
- **Headphone virtualisation**
  - **Virtual speakers in a room**: two speakers 30 degrees either side of you. Each ear hears both, with the
    delay and the shading of the head (a spherical-head model), so the sound sits in front of you rather than
    inside your head.
  - **Room model** (1.2): **Modelled** (the head model, reflections and reverb below) or **Measured (BRIR)** (a
    real room's measured responses, see below).
  - **Room size** (modelled): **Small** (a study, short decay), **Medium** (a living room, about half a second) or
    **Large** (a hall, about a second), with the walls' reflections worked out from the room's shape.
  - **Room level**: how much of the room you hear; 0 keeps just the speakers (a natural crossfeed).
  - A voice in the middle comes out with the same tone as before (the app evens out the head and room colour
    for it), so switching virtualisation on doesn't make things duller or brighter.
- **5.1 and 7.1** (1.1): the app asks Android for 7.1, then 5.1, then stereo, and the status line says which it
  got, and **"surround sound playing"** while an app really sends more than two channels. Each channel becomes its
  own virtual speaker: front pair at ±30°, centre straight ahead, surrounds at ±110° (5.1), or sides at ±90° and
  backs at ±135° (7.1), each with the room's reflections; the LFE goes to both ears. Every speaker has the front
  speakers' tone, and a centre voice sounds just like the same voice panned centre in stereo. Whether a phone
  passes 5.1 on to the capture, and whether an app sends 5.1 at all while headphones are connected (many mix down
  to stereo themselves), depends on the phone and the app. With virtualisation off, surround is mixed down to
  stereo the standard way.
- **Measured room (BRIR)** (1.2): each speaker is convolved with what a real room and a real head did to the sound
  of a loudspeaker at each ear (a binaural room impulse response): the direct sound with the ears' own cues, every
  reflection and the whole reverb.
  - **The built-in set** is a living room with seven speakers (front pair, centre, sides and backs; about 170 ms of
    reverb), recorded with in-ear microphones, made from the demo recordings that come with Impulcifer (MIT
    licence, Jaakko Pasanen).
  - **Load a BRIR file…** takes your own WAV (16/24/32-bit or float, any sample rate): 14 channels (HeSuVi's
    layout, as Impulcifer's `hesuvi.wav`), 16 (Impulcifer's `hrir.wav`) or 4 (a stereo pair: FL-left, FL-right,
    FR-left, FR-right). **Use the built-in set** goes back. A measurement of your own ears is the most convincing.
  - Each channel goes to the set's nearest speaker; a set without a centre gets a phantom centre from the front
    pair; the LFE goes to both ears.
  - **Equalise to flat** (on by default) evens out the set's tone so a centred voice sounds neutral. Turn it off for
    your own Impulcifer measurement if it already includes headphone compensation. The level is matched either way.
  - **Room level** scales everything after the first 2.5 ms (the direct sound). It adds about 21 ms of delay.
- **Pre-gain (headroom)** (1.2.3): turns the sound down by up to 12 dB before anything else (vinyl, bass, the room,
  loudness), so their boosts have room and the final −1 dBFS limiter rarely has to squeeze loud passages. Make up the
  level with the volume. 0 dB is off.
- **Vocal enhancement** (1.3.0): tick it and set **Amount** (0–100 %) to bring voices forward: they are lifted, by up to about
  12 dB at 100 %, and everything else is turned down by up to 14 dB in the same range while someone speaks or sings. It looks
  for the voice in the centre channel (films) and in the middle between left and right (most music), so a snare or a solo
  there comes up too; sound at one side only is left alone. It comes right after the pre-gain. 0 % does nothing.
- **Stereo upmix** (1.4.0): Off, Music, Movies & TV or Wide, with virtualisation on. It spreads stereo over 5.1 virtual
  speakers, as Surround Player's upmix does (the same presets; our own engine, hp_upmix.c): what is in the middle
  (voices) goes to the centre speaker, the room sound and anything out of phase to the rear pair (with a delay and a
  high-cut), and the rest and the bass stay in the front pair. Music keeps the centre light and the rears gentle; Movies
  & TV puts voices firmly in the centre; Wide opens everything out. Surround content plays as it is. A 5.1 or 7.1 capture that
  carries only stereo (nothing outside the front pair for a second) is upmixed, and handed back as soon as real
  surround sound starts; the settings show what it is doing ("Now: upmixing stereo to 5.1"), and the status line says
  "stereo upmixed to 5.1". Adds about
  43 ms of delay while it runs.
- **Bass**: a 100 Hz shelf from −12 to +12 dB.
- **Loudness (ISO 226)**: as in the ISO 226 Loudness app. **Follow the phone's volume buttons** (set the level
  your headphones play at full volume) or a **fixed level**; reference level, strength, max boost / cut,
  extrapolate, keep overall level, and **Treble above 12.5 kHz** (fade, hold, or continue the slope up to the
  bass boost).
- **Vinyl feel**: the full version from the Windows program, applied to the music before the room: **Vinyl
  amount** (0–300 %), **Mono bass below**, **Warmth** (phono-stage harmonics), **Surface noise** (only while
  something plays) and **Wow & flutter**.
- The **graph** shows the tone controls: loudness + bass (red) and the Vinyl tone (blue).

Nothing ever goes above −1 dBFS: a limiter at the end turns peaks down smoothly.

![Loudness, following the volume buttons](img/android/hpv-loudness.png)
![Vinyl feel](img/android/hpv-vinyl.png)
![About](img/android/hpv-about.png)

## Good to know

- Processing adds a little delay (tens of milliseconds), so video can look slightly out of sync.
- Phone calls, notifications and alarms are never touched.
- Only one app can use this kind of processing at a time: turn off other equaliser apps (and the phone's own
  sound effects, if they have no effect otherwise).
- Switching off, or closing the app from the notification, gives every app its normal sound back at once.
- If you hear the music twice (a delayed copy on top), the app's own sound wasn't muted. Check that Setup shows the
  first adb command as done. Since 1.2.1 the app also notices by itself when an app it took for uncapturable is
  captured after all, mutes it within a second or so, and remembers it for next time.

## About tab

The version number, credits, and **Open the user manual**, which opens this page.
