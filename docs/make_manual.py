from reportlab.lib.pagesizes import A4
from reportlab.lib.units import mm
from reportlab.lib import colors
from reportlab.lib.styles import getSampleStyleSheet, ParagraphStyle
from reportlab.lib.enums import TA_LEFT
from reportlab.platypus import (BaseDocTemplate, PageTemplate, Frame, Paragraph, Spacer, Table,
                                TableStyle, Image, PageBreak, KeepTogether, ListFlowable, ListItem, CondPageBreak)

import os
SP = os.path.dirname(os.path.abspath(__file__))   # curves.png lives beside this script
OUT = os.environ.get("MANUAL_OUT", os.path.join(SP, "ISO226_Loudness_User_Manual.pdf"))

ACCENT = colors.HexColor("#8e2b21")
INK = colors.HexColor("#222222")
MUTED = colors.HexColor("#666666")
SOFT = colors.HexColor("#f4efec")
RULE = colors.HexColor("#d8cfca")

ss = getSampleStyleSheet()
body = ParagraphStyle("body", parent=ss["Normal"], fontName="Helvetica", fontSize=10, leading=14.5, textColor=INK, spaceAfter=6)
small = ParagraphStyle("small", parent=body, fontSize=8.5, leading=12, textColor=MUTED)
h1 = ParagraphStyle("h1", parent=body, fontName="Helvetica-Bold", fontSize=16, leading=20, textColor=ACCENT, spaceBefore=14, spaceAfter=6, keepWithNext=1)
h2 = ParagraphStyle("h2", parent=body, fontName="Helvetica-Bold", fontSize=11.5, leading=15, textColor=INK, spaceBefore=8, spaceAfter=3, keepWithNext=1)
title = ParagraphStyle("title", parent=body, fontName="Helvetica-Bold", fontSize=28, leading=32, textColor=ACCENT, spaceAfter=4)
subtitle = ParagraphStyle("subtitle", parent=body, fontSize=13, leading=18, textColor=MUTED, spaceAfter=18)
cell = ParagraphStyle("cell", parent=body, fontSize=9, leading=12.5, spaceAfter=0)
cellb = ParagraphStyle("cellb", parent=cell, fontName="Helvetica-Bold")
mono = ParagraphStyle("mono", parent=body, fontName="Courier", fontSize=8.8, leading=12, spaceAfter=0)
callout = ParagraphStyle("callout", parent=body, fontSize=9.5, leading=13.5, spaceAfter=0)


def P(t, s=body):
    return Paragraph(t, s)


def bullets(items):
    return ListFlowable([ListItem(P(i), leftIndent=14, bulletColor=ACCENT) for i in items],
                        bulletType="bullet", start="\u2022", leftIndent=14, bulletFontSize=9)


def note(label, text, color=ACCENT):
    t = Table([[P("<b>%s</b>" % label, ParagraphStyle("nl", parent=callout, textColor=color)), P(text, callout)]],
              colWidths=[26 * mm, 138 * mm])
    t.setStyle(TableStyle([
        ("BACKGROUND", (0, 0), (-1, -1), SOFT), ("LINEBEFORE", (0, 0), (0, -1), 3, color),
        ("VALIGN", (0, 0), (-1, -1), "TOP"), ("LEFTPADDING", (0, 0), (-1, -1), 8),
        ("RIGHTPADDING", (0, 0), (-1, -1), 8), ("TOPPADDING", (0, 0), (-1, -1), 6), ("BOTTOMPADDING", (0, 0), (-1, -1), 6)]))
    return t


def table(rows, widths, header=True):
    data = []
    for r_i, r in enumerate(rows):
        data.append([P(c, cellb if (header and r_i == 0) else cell) for c in r])
    t = Table(data, colWidths=widths, repeatRows=1 if header else 0)
    st = [("VALIGN", (0, 0), (-1, -1), "TOP"), ("LINEBELOW", (0, 0), (-1, -1), 0.5, RULE),
          ("TOPPADDING", (0, 0), (-1, -1), 4), ("BOTTOMPADDING", (0, 0), (-1, -1), 4),
          ("LEFTPADDING", (0, 0), (-1, -1), 5), ("RIGHTPADDING", (0, 0), (-1, -1), 5)]
    if header:
        st.append(("BACKGROUND", (0, 0), (-1, 0), SOFT))
        st.append(("LINEBELOW", (0, 0), (-1, 0), 1, ACCENT))
    t.setStyle(TableStyle(st))
    return t


def footer(canv, doc):
    canv.saveState()
    canv.setFont("Helvetica", 8)
    canv.setFillColor(MUTED)
    canv.drawString(20 * mm, 12 * mm, "ISO 226 Loudness Compensation - User Manual")
    canv.drawRightString(A4[0] - 20 * mm, 12 * mm, "Page %d" % doc.page)
    canv.setStrokeColor(RULE)
    canv.line(20 * mm, 16 * mm, A4[0] - 20 * mm, 16 * mm)
    canv.restoreState()


doc = BaseDocTemplate(OUT, pagesize=A4, leftMargin=20 * mm, rightMargin=20 * mm, topMargin=18 * mm, bottomMargin=22 * mm,
                      title="ISO 226 Loudness Compensation - User Manual", author="")
frame = Frame(doc.leftMargin, doc.bottomMargin, doc.width, doc.height, id="f")
doc.addPageTemplates([PageTemplate(id="p", frames=[frame], onPage=footer)])
W = doc.width

s = []

# ---------------------------------------------------------------- cover / overview
s += [Spacer(1, 18 * mm), P("ISO 226 Loudness Compensation", title),
      P("User manual for ISO226Loudness.exe version 30 - system-wide equal-loudness (Fletcher-Munson) EQ for Windows 11", subtitle)]
s.append(P("1. What it does", h1))
s.append(P("Human hearing is not equally sensitive at all frequencies, and the difference grows as the volume drops. "
           "At low listening levels the ear loses bass and, to a lesser extent, extreme treble, so music sounds thin. "
           "The ISO 226:2003 standard describes this with a set of equal-loudness contours (the modern version of the "
           "Fletcher-Munson curves)."))
s.append(P("This program applies the matching correction to the sound of every program that plays through a Windows "
           "output device you choose. You tell it roughly how loud you are listening (10 to 120 dB SPL); it works out how "
           "much bass and treble the ear is missing at that level compared with a reference level, and boosts those "
           "frequencies accordingly. The quieter you listen, the more correction is applied. At or above the reference "
           "level the correction fades towards flat."))
s.append(Spacer(1, 4))
s.append(Image(SP + "/curves.png", width=W, height=W * 0.5))
s.append(P("Figure 1 - Correction applied at several listening levels against the default 83 dB reference "
           "(Max boost/cut 15 dB, Strength 100%). 1 kHz is always left unchanged.", small))
s.append(Spacer(1, 6))
s.append(note("Good to know",
              "The program is a controller plus a small audio driver (an Audio Processing Object, or APO) that Windows loads "
              "into its audio engine. You only ever use the single window described in this manual."))

# ---------------------------------------------------------------- requirements / install
s.append(PageBreak())
s.append(P("2. Requirements and first-time setup", h1))
s.append(P("Requirements", h2))
s.append(bullets([
    "Windows 11 (64-bit), and an administrator account (or its password) for attaching and removing the filter. From version 15 the program opens without asking; Windows asks for permission only when you press Attach or Uninstall (those buttons carry the shield symbol). Moving the sliders never asks.",
    "Shared-mode playback. Players using WASAPI Exclusive, ASIO or kernel streaming bypass the Windows audio engine "
    "and are therefore not affected by this (or any) system-wide effect. Stereo and multichannel (5.1/7.1) shared-mode streams are both processed.",
    "The device's <b>Disable all sound effects</b> option (Sound control panel > device > Enhancements) must be <b>off</b>. "
    "If it is ticked, Windows ignores every effect on that device.",
    "Either the installer ISO226Loudness-Setup-v&lt;N&gt;.exe (puts the program in Program Files with Start menu shortcuts and an entry in Settings > Apps), or the portable ISO226Loudness_v&lt;N&gt;.exe, which runs as it is. Both are the same program, and the driver is built into it."]))
s.append(P("Installing", h2))
s.append(table([
    ["Step", "What to do"],
    ["1", "Run the installer and accept the User Account Control prompt; at the end, leave <b>Open ISO 226 Loudness now</b> ticked. (Or run the portable ISO226Loudness_v&lt;N&gt;.exe.) Afterwards it is in the Start menu as <b>ISO 226 Loudness</b>. If SmartScreen warns about an unknown publisher, choose <b>More info</b> then <b>Run anyway</b> (it is not code-signed)."],
    ["2", "In the device list at the bottom of the window, tick <b>one</b> playback device to start with. Nothing is ticked when the program opens."],
    ["3", "Press <b>Attach to ticked devices</b>, confirm the dialog and allow the User Account Control prompt that follows. The program installs the driver, attaches it to the ticked device(s) and restarts the Windows Audio service. Sound drops for a few seconds."],
    ["4", "Play something in your normal player. The curve in the window is what is being applied. Move the sliders and the sound changes immediately."],
    ["5", "When you are happy, repeat steps 2-3 for any other devices (for example headphones or a DAC)."]],
    [14 * mm, W - 14 * mm]))
s.append(Spacer(1, 6))
s.append(note("What Attach changes",
              "It copies the driver to <font face='Courier'>C:\\Program Files\\ISO226APO</font>, registers it, and for each ticked device "
              "writes the effect into the device's registry entry (the original values are backed up first). It also sets "
              "Windows' <i>DisableProtectedAudioDG</i> option to 1, the same setting Equalizer APO uses, because Windows "
              "otherwise refuses to load unsigned audio effects. Uninstall reverses all of this."))
s.append(Spacer(1, 4))
s.append(note("Replaces effects",
              "On an attached device the filter replaces any vendor effect in the same slot (for example a Realtek or Dolby "
              "enhancement). It does not chain with it. Try one device first and keep Uninstall in mind.", colors.HexColor("#a0661a")))

# ---------------------------------------------------------------- window reference
s.append(P("3. The window", h1))
s.append(P("The window can be resized to any size and maximised; when it is smaller than the controls need, scroll bars appear and the mouse wheel scrolls it (hold Shift to scroll sideways). It has two tabs across the top: <b>Settings</b>, where everything below "
           "is, and <b>About</b>, which shows the program's version number and has a button that opens this manual. On the Settings tab, the curve at the top shows the "
           "gain being applied from 20 Hz to 20 kHz (the red line; it turns grey when the filter is switched off). Below it are "
           "the four loudness sliders and the pre-gain, the tick-boxes and the drop-down for the treble above 12.5 kHz, the Vinyl feel tick-box with "
           "its five sliders, the device list and four buttons."))
s.append(P("Sliders", h2))
s.append(table([
    ["Control", "Range", "What it does"],
    ["Listening level (dB SPL)", "10 - 120 (default 60)", "Your estimate of how loud the music is at your ears. This is the main control. Lower values give more bass and treble lift."],
    ["Reference level (dB SPL)", "10 - 120 (default 83)", "The level at which the music is assumed to sound correctly balanced, so no correction is needed. 83 dB is a common studio and cinema reference. Raise it for more correction at a given listening level, lower it for less."],
    ["Strength (%)", "0 - 100 (default 100)", "Scales the whole correction. 50% applies half of the calculated boost and cut."],
    ["Max boost / cut (dB)", "3 - 30 (default 15)", "Limits the largest boost or cut at any frequency. Lower it if your speakers or headphones cannot take large bass boosts."],
    ["Pre-gain (headroom) (v28)", "-12 - 0 dB (default 0, off)", "Turns the sound down before everything else (Vinyl and the loudness filters), so their boosts have room and the limiter rarely has to squeeze loud passages; make up the level with the volume. The Windows volume can't do this: it comes after the filter. Applies while the filter, Vinyl or Vocal enhancement is on; with Keep overall level unticked, the automatic cut comes on top."]],
    [38 * mm, 34 * mm, W - 72 * mm]))
s.append(P("Tick-boxes", h2))
s.append(table([
    ["Option", "Meaning"],
    ["Enabled", "Switches the filter on and off without uninstalling. Handy for A/B comparison."],
    ["Extrapolate beyond ISO 226 range (20-90 phon)", "ISO 226 only defines contours from 20 to 90 phon. With this ticked (default) the formula is extended to cover the whole 10-120 dB slider range. Untick to clamp the levels to the standard's range."],
    ["Legacy slot (try if no effect)", "Used at attach time only. Writes the effect into the older pre-Windows-10 slot. Try it only if attaching normally has no audible effect."],
    ["Keep overall level (no headroom cut; peaks are limited)", "Ticked by default. The filter does not lower the overall volume to make room for the boosts, so 1 kHz stays where it was. A limiter catches only the peaks that the boost would push past full scale: it turns all channels down together, smoothly, to -1 dBFS and lets the level come back over a quarter of a second, so loud bass is not clipped. Untick to restore the safer behaviour: the volume is reduced by the size of the largest boost."],
    ["Above 12.5 kHz (drop-down)", "ISO 226 has no data above 12.5 kHz, so you choose what the treble correction does there. <b>Fade to flat</b> (default): the boost tapers off to nothing by about 16 kHz. <b>Hold the 12.5 kHz boost</b>: keeps the 12.5 kHz gain level up to 20 kHz. <b>Continue the slope, up to the bass boost</b>: carries on the rise from 10 to 12.5 kHz at the same rate (in dB per octave), but never higher than the bass boost at the same listening level (the gain at 20 Hz), nor the Max boost / cut setting. When listening louder than the reference, the same applies to the cut. The graph shows the result."],
    ["Follow Windows volume", "Off by default. When ticked, the Listening level slider means the level at <b>full</b> Windows volume, and the filter follows the Windows volume from there: turn Windows down 10 dB and it corrects as if you were listening 10 dB quieter, with more bass and treble, like the loudness control on a hi-fi amplifier. The slider's label then also shows the level in use now, and the graph follows the volume. When Windows does the volume in software (most HDMI and USB outputs), turning down also gives the limiter room, so it stops trimming peaks that the lower volume would never let reach full scale. It follows only the main Windows volume, not an app's own volume slider, the Volume Mixer, or the volume on your amplifier or TV."]],
    [52 * mm, W - 52 * mm]))
s.append(P("Vocal enhancement (v30)", h2))
s.append(P("Tick <b>Vocal enhancement</b> (under Pre-gain) and set <b>Vocal amount</b> to bring voices forward: they are lifted, by "
           "up to about 12 dB at 100% where speech is clearest, and everything else is turned down by up to 14 dB in the same range "
           "while someone speaks or sings. It looks for the voice in the centre channel (films) and in the middle between left and "
           "right (most music), so a snare or a solo there comes up too; sound at one side only is left alone. It works on its own, "
           "with the loudness filter and Vinyl on or off, comes right after the pre-gain, and has its own limiter, so it never clips. "
           "0% does nothing; start around 50%. If loud passages sound squeezed, lower the Pre-gain. It is the same effect as in "
           "Surround Player and Surround Bridge."))
s.append(P("Vinyl feel", h2))
s.append(P("Tick <b>Vinyl feel</b> to run the sound through a stage that imitates a record played on a turntable, before the "
           "loudness correction. Its sliders are greyed out while it is off. 100% on Vinyl amount and Warmth is a realistic, "
           "subtle setting (a good record on a good turntable); go higher to make it obvious."))
s.append(table([
    ["Slider", "Range", "What it does"],
    ["Vinyl amount (%)", "0 - 300 (default 100)", "Tone and stereo width: a gentle lift around 200 Hz, a dip around 3.2 kHz, a softer top end above 10 kHz, and slightly narrower stereo (as a cartridge's crosstalk gives). The 200 Hz lift is 1 dB per 100% (+3 dB at 300%). The top-end cut and the mid dip are gentler: they reach their full -2.5 dB (above 10 kHz) and -1 dB (around 3.2 kHz) only at 300%, and the mid dip is never allowed to sink below the level the curve reaches at 6-7 kHz, so there is no separate notch in the mids, just an easing into the treble roll-off. At 300%: about -0.5 dB at 3.2 kHz, -1.3 dB at 10 kHz, -2.3 dB at 15 kHz."],
    ["Mono bass below (Hz)", "off, 40 - 300 (default 150)", "Bass below this frequency is made mono, as records are cut. Below 40 it is off."],
    ["Warmth (%)", "0 - 300 (default 30)", "Adds 2nd harmonic (and a little 3rd), more on louder passages, like a phono stage. On a loud tone: 2nd harmonic at -37 dB at 30%, -27 dB at 100%, -17 dB at 300%."],
    ["Surface noise (%)", "off, 1 - 100 (default off)", "Record surface noise: a quiet hiss, ticks and the odd louder pop. At 100%: hiss around -50 dBFS, several ticks a second, a pop every few seconds (a well-played record). Heard only while something is playing."],
    ["Wow & flutter (%)", "off, 1 - 100 (default off)", "A slow, slightly irregular wobble in pitch, as from a turntable's speed variation, plus a faint fast flutter. At 100%: up to about 0.3%, like a worn or budget deck; most noticeable on piano and long held notes. Adds about 2 ms of delay while it is on."]],
    [38 * mm, 34 * mm, W - 72 * mm]))
s.append(P("Device list and buttons", h2))
s.append(table([
    ["Item", "Meaning"],
    ["Device list", "Your active playback devices. The State column shows <i>filter attached</i> for devices that already have the driver. Tick the ones you want to act on."],
    ["Attach to ticked devices", "Installs (or updates) the driver and attaches it to the ticked devices. Press it again after getting a new version of the program, to replace the driver."],
    ["Refresh list", "Re-reads the devices, for example after plugging in a DAC. Your tick-boxes are kept."],
    ["Uninstall", "Removes the filter from every attached device, restores the original device settings and the Windows audio-process setting, and unregisters the driver."],
    ["Show driver log", "Opens the diagnostic log in Notepad (see section 6)."]],
    [42 * mm, W - 42 * mm]))

# ---------------------------------------------------------------- using it
s.append(PageBreak())
s.append(P("4. Using it well", h1))
s.append(P("Setting the listening level", h2))
s.append(P("Windows cannot know how loud your speakers are in the room, so the Listening level slider is an estimate that "
           "<b>you</b> set. The quickest way to make it meaningful:"))
s.append(bullets([
    "Play typical music at the volume you normally use.",
    "Hold a phone sound-level meter app (or a proper SPL meter) at your listening position and note the average reading, ignoring brief peaks.",
    "Set the Listening level slider to that figure. Do the same for headphones if you have a way to measure them; otherwise judge by ear.",
    "When you turn the volume down later, move the slider down with it. Turn up, and move it up.",
    "Or let it follow the volume for you: turn Windows up to full (100), set the amplifier so that is a normal loud level, measure as above, set the slider to that figure and tick <b>Follow Windows volume</b>. From then on, use the Windows volume and the filter keeps up by itself."]))
s.append(P("Why it needs telling: the filter works on the sound before Windows applies its volume, and the amplifier's volume comes "
           "later still, so it cannot hear how loud the music ends up. Follow Windows volume covers the Windows part; if you "
           "control the volume on the amplifier, keep setting the slider by hand."))
s.append(P("As a rough guide: 40-50 dB is quiet background listening, 60-70 dB is relaxed listening, 80-85 dB is loud, near cinema reference."))
s.append(P("Typical starting settings", h2))
s.append(table([
    ["Situation", "Listening", "Reference", "Strength", "Max boost/cut"],
    ["Quiet late-night listening", "35-45", "83", "100", "15"],
    ["Normal living-room volume", "55-65", "83", "100", "15"],
    ["Small speakers or headphones that distort with bass", "50", "83", "70", "8-10"],
    ["Subtle touch only", "any", "83", "40-50", "15"]],
    [62 * mm, 24 * mm, 24 * mm, 22 * mm, W - 132 * mm]))
s.append(P("Example gains", h2))
s.append(P("Gain at selected frequencies with the default Reference 83 dB, Strength 100% and Max boost/cut 15 dB:"))
s.append(table([
    ["Listening level", "31.5 Hz", "125 Hz", "1 kHz", "4 kHz", "10 kHz"],
    ["30 dB SPL", "+15.0", "+13.4", "0.0", "-2.4", "+3.1"],
    ["50 dB SPL", "+15.0", "+8.9", "0.0", "-1.3", "+2.3"],
    ["70 dB SPL", "+6.2", "+3.6", "0.0", "-0.5", "+1.0"]],
    [34 * mm, 26 * mm, 26 * mm, 26 * mm, 26 * mm, W - 138 * mm]))
s.append(P("Values in dB, rounded. At low listening levels the raw bass correction exceeds 15 dB, which is why the "
           "Max boost/cut limit matters.", small))
s.append(P("Hearing the effect", h2))
s.append(P("Use the <b>Enabled</b> tick-box to flip between filtered and unfiltered sound at a low volume. The filtered sound should "
           "feel fuller without sounding boomy. If it sounds too heavy, lower Strength or the Max boost/cut limit rather than "
           "moving the Listening slider away from your real volume."))
s.append(P("How the correction is calculated", h2))
s.append(P("For each of the 29 ISO 226 frequencies the program computes the sound pressure level needed to match the loudness "
           "of 1 kHz at the listening level and again at the reference level. The difference between the two is the gain, "
           "limited by Max boost/cut and scaled by Strength. A chain of 29 overlapping peaking filters, one at each of those frequencies, is fitted to that "
           "curve by least squares and applied to the audio in real time. Since version 13 the fit follows the curve between the "
           "standard's frequencies as well, to within 0.3 dB from 20 Hz to 12.5 kHz (earlier versions dipped by up to 2.8 dB "
           "between them in the bass). Since version 14 the peaks that Keep overall level lets through are turned down by a proper "
           "limiter instead of being clipped, which could audibly distort loud music with a large bass boost. Press Attach "
           "again with the new version to update the driver."))

# ---------------------------------------------------------------- uninstall
s.append(CondPageBreak(55 * mm))
s.append(P("5. Removing it", h1))
s.append(bullets([
    "Installed with the installer: Settings > Apps > Installed apps > ISO 226 Loudness Compensation > Uninstall. That takes the filter off every device first (exactly as the Uninstall button does) and then removes the program and its shortcuts.",
    "Or start the program, press <b>Uninstall</b> and confirm. Sound drops briefly while Windows Audio restarts.",
    "This restores each device's original effect settings from the backup made at attach time, restores the Windows protected-audio setting to its previous value, and unregisters the driver.",
    "If a file cannot be deleted because Windows still has it loaded, it is cleared at the next restart. Deleting the exe afterwards leaves nothing else behind except the small settings key described in section 8."]))

s.append(P("Updating: run the new installer. If the filter is attached, its driver is replaced straight away (Windows Audio "
           "restarts briefly); your settings are kept. With the portable exe, run it, tick the attached device(s) and press "
           "Attach again.", body))
s.append(P("Since version 15 the program no longer asks for administrator rights every time it opens: it runs as you, and "
           "Windows asks only when you press Attach or Uninstall. The installer lets it save the slider settings without "
           "asking. With the portable exe, Windows asks once, the first time you move a slider, and never again.", body))

# ---------------------------------------------------------------- troubleshooting
s.append(CondPageBreak(55 * mm))
s.append(P("6. Troubleshooting", h1))
s.append(table([
    ["Symptom", "What to try"],
    ["Player shows an error, or there is no sound, after attaching", "Run the program and press <b>Uninstall</b> to get sound back. Then press <b>Show driver log</b> and look at the last lines. If the log has no entry from AUDIODG.EXE, Windows is not loading the driver - check that Attach completed without errors and that you pressed it from the current version. Send the log to whoever supports you."],
    ["No change in sound", "Check that <b>Enabled</b> is ticked and Strength is above 0. Make sure your player is not using WASAPI Exclusive, ASIO or a bit-perfect mode. Try attaching again with <b>Legacy slot</b> ticked. Check that the player is actually using the device you attached."],
    ["Nothing at all is processed on a device (log shows no entries from AUDIODG.EXE) although everything looks attached", "Most likely <b>Disable all sound effects</b> is ticked for that device. Windows then skips every audio effect, including this one, for all programs. Press Win+R, run <font face='Courier'>mmsys.cpl</font>, double-click the device, open the <b>Enhancements</b> tab and <b>untick Disable all sound effects</b>. (In Settings > System > Sound > the device > Advanced, make sure audio enhancements are on.) This can get switched on by itself when you change speaker configuration or try other effects. The status file (section 8) shows it as <font face='Courier'>{1da5d803-...},5 = dword 1</font>; 0 or absent is correct."],
    ["Stereo and surround (for example 6-channel PCM over HDMI)", "Both work, and the filter is applied to every channel of a stream, including a subwoofer/LFE channel. The log shows the stream format Windows chose (for example <font face='Courier'>ch=6 ... fs=96000</font>). Surround only reaches the filter if the player uses <b>shared-mode</b> WASAPI and the device's format (Sound control panel > device > Advanced, and Configure) is a multichannel one. A player in WASAPI <b>Exclusive</b> mode bypasses the filter; turn off 'Allow applications to take exclusive control' in the device's Advanced tab, or choose the player's shared-mode output, to make it pass through."],
    ["Stereo material suddenly plays as 5.1, or the sound changes after setting the device to 5.1", "Setting a device to 5.1 in Configure makes Windows add its own 'Home Theater' speaker-fill effect, which spreads stereo over all the speakers. Set the device back to Stereo (Configure > Stereo) if you do not want that, and use Uninstall followed by a restart if the device is in an odd state."],
    ["Nothing works and you are not sure why", "Press Attach once on a single device, play audio for ten seconds, then open <font face='Courier'>C:\\ProgramData\\ISO226APO\\status.txt</font> and <font face='Courier'>apo.log</font>. The status file says whether the driver file exists and loads, whether the Windows Audio service is running, and lists the effect entries of each device. A healthy log contains lines for <i>LockForProcess</i> and <i>first APOProcess</i> from AUDIODG.EXE. If it does not, work through the rows above, then try Uninstall, a restart, and a single Attach."],
    ["Sound is distorted or harsh on loud tracks", "Set a <b>Pre-gain</b> of about the boost you use (for example -6 dB), lower Max boost/cut or Strength, or untick <b>Keep overall level</b> so the program cuts the volume to make room for the boosts."],
    ["Sound is too quiet", "Tick <b>Keep overall level</b> (default). If it is already ticked, raise your player or system volume; the bass boost is applied at the listening level you chose."],
    ["The exe disappears or will not run", "Windows Defender or SmartScreen may have removed or blocked it because it is not signed. Open Windows Security > Virus and threat protection > Protection history, restore it and choose Allow on device. Right-click the file > Properties > Unblock if that box is shown."],
    ["No log file", "The log (<font face='Courier'>C:\\ProgramData\\ISO226APO\\apo.log</font>) is created when you press Attach and is filled when an app plays audio on an attached device. ProgramData is a hidden folder; paste the path into the Explorer address bar."],
    ["A new device is not listed", "Plug it in, then press <b>Refresh list</b>. Only active playback devices are shown."]],
    [52 * mm, W - 52 * mm]))

# ---------------------------------------------------------------- limitations
s.append(CondPageBreak(55 * mm))
s.append(P("7. Limitations and safety notes", h1))
s.append(bullets([
    "<b>Not code-signed.</b> Windows 11 features such as Smart App Control, or enterprise policies, may block the driver or the exe.",
    "<b>Security setting.</b> Attach turns off Windows' protected audio process (DisableProtectedAudioDG) so the unsigned driver can load. This slightly reduces protection for DRM-restricted audio paths. Uninstall restores the previous value.",
    "<b>The level slider is an estimate.</b> The program has no way to measure real sound pressure. Calibrate with a meter as described in section 4.",
    "<b>Range.</b> ISO 226 covers 20-90 phon and 20 Hz-12.5 kHz. Beyond that the program extrapolates, so the extremes of the 10-120 dB range are approximate.",
    "<b>Per device.</b> The filter only acts on devices you attached it to. It does not follow a player to a different device.",
    "<b>Exclusive and direct modes</b> (WASAPI Exclusive, ASIO, kernel streaming, bitstreamed audio) bypass the filter.",
    "<b>All channels get the same curve.</b> In surround the same correction is applied to every channel, including the subwoofer/LFE channel, which may add more bass boost than you want there. Lower Max boost/cut if so.",
    "<b>Unofficial software.</b> It edits audio device settings in the registry. Use it at your own risk and try a single device first."]))

# ---------------------------------------------------------------- technical
s.append(CondPageBreak(55 * mm))
s.append(P("8. Technical reference", h1))
s.append(table([
    ["Item", "Location / value"],
    ["Driver file", "C:\\Program Files\\ISO226APO\\iso226_apo.dll (copied from inside the exe at Attach)"],
    ["Driver CLSID", "{48A686E6-241A-428D-B4B5-677587FBA0A1}"],
    ["Settings (live-reloaded)", "HKLM\\SOFTWARE\\ISO226APO - DWORDs: ListenDb, RefDb, StrengthPct, LimitDb, Enabled, Extrapolate, KeepLevel"],
    ["Backups of original device settings", "HKLM\\SOFTWARE\\ISO226APO\\Backup\\&lt;device id&gt;"],
    ["Device effect entries", "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\MMDevices\\Audio\\Render\\&lt;id&gt;\\FxProperties"],
    ["Windows setting changed", "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Audio\\DisableProtectedAudioDG (previous value backed up and restored on Uninstall)"],
    ["Diagnostic log", "C:\\ProgramData\\ISO226APO\\apo.log (capped at about 1 MB). Shows stream format, channel count and sample rate when Windows loads the driver"],
    ["Status report", "C:\\ProgramData\\ISO226APO\\status.txt - rewritten whenever the program starts or refreshes: driver file present/loadable, Audio service state, current settings, and every device's effect entries"],
    ["Per-device switch to check", "...\\FxProperties value {1da5d803-d492-4edd-8c23-e0c0ffee7f0e},5 = 1 means Disable all sound effects is ON (the driver will not be used)"],
    ["Audio processing", "32-bit float shared-mode streams, in-place, cascade of 29 peaking biquads (Q = 2.15, least-squares fit on a 4-per-third-octave grid) designed per sample rate; peak limiter at -1 dBFS (linked across channels, no added latency, 30 ms hold, 250 ms release)"]],
    [48 * mm, W - 48 * mm]))

doc.build(s)
print("built", OUT)
