# ISO 226 Loudness for Android — user manual (version 1.3; Car edition 1.1)

System-wide loudness compensation for Android 10 and later: at low volume the ear loses bass first, and
treble to a lesser extent (the ISO 226 equal-loudness curves, the modern Fletcher-Munson curves). The app
puts back what the ear is missing, through Android's own system-wide equaliser (DynamicsProcessing), so it
works on everything the phone plays. No root needed.

**Download:** [bin/ISO226Loudness-Android.apk](../bin/ISO226Loudness-Android.apk). Allow installing from
your browser or file manager when Android asks.

## Settings tab

![The filter switch, the graph and the listening level](img/android/loud-settings.png)
![The curve](img/android/loud-curve.png)
![Treble above 12.5 kHz, and Vinyl](img/android/loud-vinyl.png)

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
  - **Pre-gain (headroom)** (1.3): turns the sound down by up to 12 dB before the filter, so its boosts have room
    and the limiter rarely has to squeeze loud passages. Make up the level with the volume. With Keep overall level
    off, the automatic cut by the largest boost comes on top of this.
  - **Vocal presence** (1.4, the car edition 1.2): tick it and set **Amount** (0–100 %) to make voices clearer: the range where
    speech is clearest is lifted (about +7 dB at 3 kHz and +5 dB at 1.1 kHz at 100 %) and a little low-mid mud is taken out
    (−2 dB at 250 Hz); the green line on the graph. Android's equaliser can't tell a voice from the instruments around it,
    so unlike the Windows version and the Headphone Virtualiser it can't turn those down while someone speaks; start
    around 50 %.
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

## Car edition (for Android Auto)

![The Car edition's Android Auto settings](img/android/car-auto.png)

**Download:** [bin/ISO226Loudness-Android-Car.apk](../bin/ISO226Loudness-Android-Car.apk). A separate app, *ISO 226
Loudness Car*, built from the same code: it installs alongside the standard one (use one or the other, not both at
once, as only one can process the sound). Everything above works the same, plus:

- **Per-app mode** (on by default): the filter goes on each music app's own sound rather than on the phone's output,
  so it travels with the music wherever Android sends it, Android Auto included. The standard app's single effect on
  the phone's output may not reach Android Auto, depending on the phone. Apps that announce themselves to equaliser
  apps (many music players do) are processed straight away. For every app, run this once from a computer with adb
  (USB debugging on); the app shows it with a Copy button:

  ```
  adb shell pm grant com.willpaulsmith.iso226loudness.car android.permission.DUMP
  ```

  The status line names the apps being processed. Apps that refuse audio effects play unprocessed.
- **Use a fixed listening level in the car** (on by default): while Android Auto is connected (Android is then in car
  mode), the **Listening level in the car** slider is used in place of the phone's volume, because the car's own volume
  knob can't be seen from the phone. Set it to how loud you usually listen when driving (75 dB SPL to start). Out of the
  car, the usual setting (following the volume buttons, or the fixed level) comes back by itself. The screen shows
  whether the phone is in the car now.
- The app's screen stays on the phone: Android Auto only shows certain kinds of app (music players, maps, messaging)
  on the car's display.

## About tab

![About](img/android/loud-about.png)

The version number, and **Open the user manual**, which opens this page.
