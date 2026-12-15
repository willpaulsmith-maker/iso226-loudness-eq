# ISO 226 Loudness for Android — user manual (version 1.2)

System-wide loudness compensation for Android 10 and later: at low volume the ear loses bass first, and
treble to a lesser extent (the ISO 226 equal-loudness curves, the modern Fletcher-Munson curves). The app
puts back what the ear is missing, through Android's own system-wide equaliser (DynamicsProcessing), so it
works on everything the phone plays. No root needed.

**Download:** [bin/ISO226Loudness-Android.apk](../bin/ISO226Loudness-Android.apk). Allow installing from
your browser or file manager when Android asks.

## Settings tab

- **Loudness filter on**: starts the filter. It keeps running in the background with a notification.
  The status line under it says what it is doing; the graph shows the filter (solid line) and, when Vinyl
  is on, its tone.
- **Listening level**
  - **Follow the phone's volume buttons** (the default): set **Level at full volume** to how loud your
    usual headphones or speaker play at full volume (about 100 dB SPL is typical for headphones). Turning the
    volume down then adds more correction, like the loudness button on a hi-fi amplifier. The line below
    shows the volume step, the output and the level being used.
  - **Fixed level**: set the **Listening level** yourself (10–120 dB SPL).
- **Curve**
  - **Reference level** (default 83 dB SPL): the level the music sounds right at; no correction there.
  - **Strength** scales the whole correction; **Max boost / cut** limits it at any frequency.
  - **Extrapolate** goes beyond the standard's 20–90 phon range.
  - **Keep overall level**: no volume cut; peaks the boost pushes past full scale are turned down by a limiter.
  - **Treble above 12.5 kHz** (1.2): ISO 226 has no data there, so choose what the treble boost does:
    **Fade the boost to flat** (as before), **Hold the 12.5 kHz boost** up to 20 kHz, or **Continue the
    slope** at the same dB per octave, never past the bass boost or Max boost / cut.
- **Vinyl**: **Vinyl tone** adds a rumble filter, a little low-mid body around 200 Hz, a softer top and a
  small dip at 3.2 kHz. **Vinyl amount** goes to 300 % (1.2): 100 % is subtle; the 200 Hz body grows with
  the amount, while the softer top (−2.5 dB from 10 kHz) and the dip reach their full depth only at 300 %.
  The Windows version's mono bass, crosstalk, warmth, surface noise and wow & flutter need to mix the
  channels, add harmonics or noise, or delay the sound, which Android's system-wide equaliser can't do
  without a rooted phone.
- **Start when the phone starts**.

Only one app can use Android's system-wide audio effect at a time: turn off other equaliser apps (and your
phone's own sound effects, if it has an option for them) if the filter has no effect.

## About tab

The version number, and **Open the user manual**, which opens this page.
