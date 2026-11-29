#!/usr/bin/env python3
"""
ISO 226:2003 equal-loudness compensation for Windows 11 (via Equalizer APO).

Slider = your estimated listening level (10-120 dB SPL). The app computes
    gain(f) = D(f, listening) - D(f, reference)
where D(f, N) = Lp(f, N) - N is the extra SPL the ear needs at f to match
the loudness of 1 kHz at N phon (ISO 226:2003 contour). It writes the result
as a GraphicEQ + Preamp include file that Equalizer APO reloads live, so it
applies to every output device Equalizer APO is installed on.

Usage:
    python iso226_eq.py                  # GUI
    python iso226_eq.py --dump 60 83     # print "freq gain" table (for gnuplot)
"""
import json
import math
import os
import subprocess
import sys
import tempfile
import urllib.request

# ---- ISO 226:2003 Table 1 -------------------------------------------------
F  = [20, 25, 31.5, 40, 50, 63, 80, 100, 125, 160, 200, 250, 315, 400, 500,
      630, 800, 1000, 1250, 1600, 2000, 2500, 3150, 4000, 5000, 6300, 8000,
      10000, 12500]
AF = [0.532, 0.506, 0.480, 0.455, 0.432, 0.409, 0.387, 0.367, 0.349, 0.330,
      0.315, 0.301, 0.288, 0.276, 0.267, 0.259, 0.253, 0.250, 0.246, 0.244,
      0.243, 0.243, 0.243, 0.242, 0.242, 0.245, 0.254, 0.271, 0.301]
LU = [-31.6, -27.2, -23.0, -19.1, -15.9, -13.0, -10.3, -8.1, -6.2, -4.5,
      -3.1, -2.0, -1.1, -0.4, 0.0, 0.3, 0.5, 0.0, -2.7, -4.1,
      -1.0, 1.7, 2.5, 1.2, -2.1, -7.1, -11.2, -10.7, -3.1]
TF = [78.5, 68.7, 59.5, 51.1, 44.0, 37.5, 31.5, 26.5, 22.1, 17.9,
      14.4, 11.4, 8.6, 6.2, 4.4, 3.0, 2.2, 2.4, 3.5, 1.7,
      -1.3, -4.2, -6.0, -5.4, 1.5, 6.0, 12.6, 13.9, 12.3]

ISO_MIN, ISO_MAX = 20.0, 90.0          # range the standard actually covers
EAPO_DEFAULT_DIR = r"C:\Program Files\EqualizerAPO"
EAPO_URL = ("https://sourceforge.net/projects/equalizerapo/files/1.4.2/"
            "EqualizerAPO-x64-1.4.2.exe/download")
EAPO_PAGE = "https://sourceforge.net/projects/equalizerapo/"
INCLUDE_NAME = "iso226_loudness.txt"
SETTINGS = os.path.join(os.environ.get("APPDATA", "."), "iso226_eq.json")


def spl_at_phon(i, phon):
    """SPL (dB) at table frequency i that sounds as loud as `phon` at 1 kHz."""
    af, lu, tf = AF[i], LU[i], TF[i]
    a = 4.47e-3 * (10 ** (0.025 * phon) - 1.15) + \
        (0.4 * 10 ** ((tf + lu) / 10 - 9)) ** af
    return (10 / af) * math.log10(max(a, 1e-12)) - lu + 94


def deviation(i, phon):
    return spl_at_phon(i, phon) - phon


def compensation(listen, ref, strength=1.0, limit=15.0, extrapolate=True):
    """Per-band gain in dB (one value per table frequency)."""
    if not extrapolate:
        listen = min(max(listen, ISO_MIN), ISO_MAX)
        ref = min(max(ref, ISO_MIN), ISO_MAX)
    g = [strength * (deviation(i, listen) - deviation(i, ref))
         for i in range(len(F))]
    return [max(-limit, min(limit, x)) for x in g]


def build_config(listen, ref, strength, limit, extrapolate, enabled=True):
    if not enabled:
        return "# ISO 226 compensation bypassed\nPreamp: 0 dB\n"
    g = compensation(listen, ref, strength, limit, extrapolate)
    pts = list(zip(F, g)) + [(16000, g[-1]), (20000, g[-1])]
    pre = -max(0.0, max(g))                      # headroom so boosts can't clip
    eq = "; ".join(f"{f:g} {x:.2f}" for f, x in pts)
    return (f"# ISO 226:2003 compensation - listening {listen:.0f} dB SPL, "
            f"reference {ref:.0f} dB SPL\n"
            f"Preamp: {pre:.1f} dB\nGraphicEQ: {eq}\n")


# ---- Equalizer APO detection / install / elevation ---------------------------
def eapo_dir():
    """Equalizer APO install folder, or None if not installed."""
    try:
        import winreg
        for view in (winreg.KEY_WOW64_64KEY, winreg.KEY_WOW64_32KEY):
            try:
                with winreg.OpenKey(winreg.HKEY_LOCAL_MACHINE,
                                    r"SOFTWARE\EqualizerAPO", 0,
                                    winreg.KEY_READ | view) as k:
                    p = winreg.QueryValueEx(k, "InstallPath")[0]
                    if os.path.isdir(p):
                        return p
            except OSError:
                pass
    except ImportError:
        pass
    return EAPO_DEFAULT_DIR if os.path.isdir(EAPO_DEFAULT_DIR) else None


def default_cfg_path():
    return os.path.join(eapo_dir() or EAPO_DEFAULT_DIR, "config", INCLUDE_NAME)


def is_admin():
    try:
        import ctypes
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


def relaunch_admin():
    import ctypes
    if getattr(sys, "frozen", False):
        exe, args = sys.executable, " ".join(f'"{a}"' for a in sys.argv[1:])
    else:
        exe, args = sys.executable, " ".join(f'"{a}"' for a in sys.argv)
    ctypes.windll.shell32.ShellExecuteW(None, "runas", exe, args, None, 1)


def download_and_install_eapo(log):
    """Download the official installer and run it (interactive: the wizard's
    last page is where you tick the playback devices)."""
    dest = os.path.join(tempfile.gettempdir(), "EqualizerAPO-setup.exe")
    log("Downloading Equalizer APO...")
    req = urllib.request.Request(EAPO_URL, headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=60) as r, open(dest, "wb") as fh:
        fh.write(r.read())
    if os.path.getsize(dest) < 500_000:
        raise OSError("download looks wrong (file too small)")
    log("Running installer - tick your playback devices on the last page.")
    subprocess.run([dest], check=False)
    return eapo_dir()


APO_KEY = r"SOFTWARE\ISO226APO"


def apo_installed():
    try:
        import winreg
        winreg.CloseKey(winreg.OpenKey(
            winreg.HKEY_LOCAL_MACHINE,
            r"SOFTWARE\Classes\CLSID\{48A686E6-241A-428D-B4B5-677587FBA0A1}\InprocServer32",
            0, winreg.KEY_READ | winreg.KEY_WOW64_64KEY))
        return True
    except Exception:
        return False


def resource_path(name):
    """Find a file bundled by PyInstaller (or sitting next to the script / in apo\\)."""
    base = getattr(sys, "_MEIPASS", os.path.dirname(os.path.abspath(__file__)))
    for p in (os.path.join(base, name), os.path.join(base, "apo", name)):
        if os.path.exists(p):
            return p
    return None


def run_ps(args):
    ps1 = resource_path("install_apo.ps1")
    if not ps1:
        raise OSError("install_apo.ps1 not found")
    cmd = ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass",
           "-File", ps1] + args
    r = subprocess.run(cmd, capture_output=True, text=True,
                       creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    return r.returncode, (r.stdout + r.stderr).strip()


def list_endpoints():
    rc, out = run_ps(["-Action", "List", "-AsJson"])
    if rc != 0:
        raise OSError(out or "could not list playback devices")
    data = json.loads(out) if out else []
    return data if isinstance(data, list) else [data]


def write_apo_registry(listen, ref, strength, limit, enabled, extrap):
    """Settings the custom APO (iso226_apo.dll) watches and live-reloads."""
    import winreg
    vals = {"ListenDb": listen, "RefDb": ref, "StrengthPct": strength,
            "LimitDb": limit, "Enabled": int(enabled), "Extrapolate": int(extrap)}
    with winreg.CreateKeyEx(winreg.HKEY_LOCAL_MACHINE, APO_KEY, 0,
                            winreg.KEY_SET_VALUE | winreg.KEY_WOW64_64KEY) as k:
        for name, val in vals.items():
            winreg.SetValueEx(k, name, 0, winreg.REG_DWORD, int(round(val)))


def ensure_include(path):
    """Make Equalizer APO's config.txt include our file. True if it changed."""
    main = os.path.join(os.path.dirname(path), "config.txt")
    line = f"Include: {os.path.basename(path)}"
    text = open(main).read() if os.path.exists(main) else ""
    if line in text:
        return False
    with open(main, "a") as fh:
        fh.write(("\n" if text and not text.endswith("\n") else "") + line + "\n")
    return True


# ---- GUI --------------------------------------------------------------------
def run_gui():
    import tkinter as tk
    from tkinter import filedialog, messagebox

    try:
        import ctypes
        ctypes.windll.shcore.SetProcessDpiAwareness(1)
    except Exception:
        pass

    root = tk.Tk()
    root.title("ISO 226 Loudness Compensation")

    v = {
        "listen": tk.DoubleVar(value=60), "ref": tk.DoubleVar(value=83),
        "strength": tk.DoubleVar(value=100), "limit": tk.DoubleVar(value=15),
        "enabled": tk.BooleanVar(value=True),
        "extrap": tk.BooleanVar(value=True),
        "path": tk.StringVar(value=default_cfg_path()),
    }
    try:
        with open(SETTINGS) as fh:
            for k, val in json.load(fh).items():
                if k in v:
                    v[k].set(val)
    except Exception:
        pass
    if not os.path.isdir(os.path.dirname(v["path"].get())):
        v["path"].set(default_cfg_path())

    status = tk.StringVar()
    have_dll = resource_path("iso226_apo.dll") is not None
    backend = "apo" if ("--apo" in sys.argv or
                        ("--eapo" not in sys.argv and (apo_installed() or have_dll))) else "eapo"
    root.title("ISO 226 Loudness Compensation (%s)" %
               ("custom APO" if backend == "apo" else "Equalizer APO"))
    W, H, PAD = 640, 260, 40
    canvas = tk.Canvas(root, width=W, height=H, bg="white")
    canvas.grid(row=0, column=0, columnspan=3, padx=8, pady=8)

    def draw(g):
        canvas.delete("all")
        ymax = max(5, max(g)) + 2
        ymin = min(-5, min(g)) - 2
        lx = lambda f: PAD + (math.log10(f) - math.log10(20)) / 3 * (W - PAD - 10)
        ly = lambda d: 10 + (ymax - d) / (ymax - ymin) * (H - PAD - 10)
        for f in (20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000):
            canvas.create_line(lx(f), 10, lx(f), H - PAD, fill="#ddd")
            canvas.create_text(lx(f), H - PAD + 12,
                               text=f"{f/1000:g}k" if f >= 1000 else str(f),
                               font=("Segoe UI", 8))
        step = 5 if ymax - ymin < 40 else 10
        d = math.ceil(ymin / step) * step
        while d <= ymax:
            canvas.create_line(PAD, ly(d), W - 10, ly(d),
                               fill="#888" if d == 0 else "#ddd")
            canvas.create_text(PAD - 6, ly(d), text=str(int(d)), anchor="e",
                               font=("Segoe UI", 8))
            d += step
        canvas.create_text(W // 2, H - 8, text="Hz  /  gain (dB)",
                           font=("Segoe UI", 8))
        xy = []
        for f, x in zip(F, g):
            xy += [lx(f), ly(x)]
        canvas.create_line(*xy, fill="#c0392b", width=2, smooth=True)

    pending = {"id": None}

    def apply(*_):
        g = compensation(v["listen"].get(), v["ref"].get(),
                         v["strength"].get() / 100, v["limit"].get(),
                         v["extrap"].get())
        draw(g if v["enabled"].get() else [0.0] * len(F))
        if pending["id"]:
            root.after_cancel(pending["id"])
        pending["id"] = root.after(150, write)

    def write():
        pending["id"] = None
        if backend == "apo":
            try:
                write_apo_registry(v["listen"].get(), v["ref"].get(),
                                   v["strength"].get(), v["limit"].get(),
                                   v["enabled"].get(), v["extrap"].get())
                status.set("Applied to custom APO (HKLM\\SOFTWARE\\ISO226APO)")
            except Exception as e:
                status.set(f"Registry write failed ({e}). Run as administrator.")
            try:
                with open(SETTINGS, "w") as fh:
                    json.dump({k: x.get() for k, x in v.items()}, fh)
            except OSError:
                pass
            return
        cfg = build_config(v["listen"].get(), v["ref"].get(),
                           v["strength"].get() / 100, v["limit"].get(),
                           v["extrap"].get(), v["enabled"].get())
        try:
            with open(v["path"].get(), "w") as fh:
                fh.write(cfg)
            ensure_include(v["path"].get())
            status.set("Applied: " + v["path"].get())
        except OSError as e:
            status.set(f"Write failed ({e}). Is Equalizer APO installed?")
        try:
            with open(SETTINGS, "w") as fh:
                json.dump({k: x.get() for k, x in v.items()}, fh)
        except OSError:
            pass

    def slider(row, label, key, lo, hi):
        tk.Label(root, text=label).grid(row=row, column=0, sticky="w", padx=8)
        tk.Scale(root, from_=lo, to=hi, orient="horizontal", length=420,
                 resolution=1, variable=v[key], command=apply
                 ).grid(row=row, column=1, columnspan=2, sticky="ew")

    slider(1, "Listening level (dB SPL)", "listen", 10, 120)
    slider(2, "Reference level (dB SPL)", "ref", 10, 120)
    slider(3, "Strength (%)", "strength", 0, 100)
    slider(4, "Max boost/cut (dB)", "limit", 3, 30)

    tk.Checkbutton(root, text="Enabled", variable=v["enabled"], command=apply
                   ).grid(row=5, column=0, sticky="w", padx=8)
    tk.Checkbutton(root, text="Extrapolate beyond ISO 226 range (20-90 phon)",
                   variable=v["extrap"], command=apply
                   ).grid(row=5, column=1, sticky="w")

    def install():
        try:
            d = download_and_install_eapo(status.set)
        except Exception as e:
            status.set(f"Auto-download failed ({e}).")
            if messagebox.askyesno("Download failed",
                                   "Open the Equalizer APO download page in your browser?"):
                import webbrowser
                webbrowser.open(EAPO_PAGE)
            return
        if d:
            v["path"].set(default_cfg_path())
            apply()
            messagebox.showinfo("Installed",
                                "Equalizer APO is installed. Reboot (or restart "
                                "the audio service) so it attaches to your devices.")
        else:
            status.set("Equalizer APO still not detected.")

    def devices():
        d = eapo_dir()
        if not d:
            messagebox.showwarning("Not installed", "Install Equalizer APO first.")
            return
        for name in ("DeviceSelector.exe", "Configurator.exe"):
            p = os.path.join(d, name)
            if os.path.exists(p):
                subprocess.Popen([p])
                return

    def choose_endpoints():
        try:
            eps = list_endpoints()
        except Exception as e:
            messagebox.showerror("Playback devices", f"Could not list devices:\n{e}")
            return None
        if not eps:
            messagebox.showinfo("Playback devices", "No active playback devices found.")
            return None
        dlg = tk.Toplevel(root)
        dlg.title("Attach filter to playback devices")
        dlg.transient(root)
        dlg.grab_set()
        tk.Label(dlg, justify="left", text=(
            "Tick the devices to attach the loudness filter to.\n"
            "Tip: try one device first. It replaces any vendor effect in\n"
            "that slot on the device (Uninstall restores the original).")
        ).pack(padx=12, pady=8, anchor="w")
        boxes = []
        for i, ep in enumerate(eps):
            var = tk.BooleanVar(value=(i == 0 or bool(ep.get("Attached"))))
            text = f"{ep.get('Name') or '?'}  -  {ep.get('Adapter') or ''}"
            if ep.get("Attached"):
                text += "   [attached]"
            tk.Checkbutton(dlg, text=text, variable=var).pack(anchor="w", padx=12)
            boxes.append(var)
        result = {"idx": None}

        def ok():
            result["idx"] = [str(eps[i]["Index"]) for i, b in enumerate(boxes) if b.get()]
            dlg.destroy()
        row = tk.Frame(dlg)
        row.pack(pady=10)
        tk.Button(row, text="Select all",
                  command=lambda: [b.set(True) for b in boxes]).pack(side="left", padx=4)
        tk.Button(row, text="Install", command=ok).pack(side="left", padx=4)
        tk.Button(row, text="Cancel", command=dlg.destroy).pack(side="left", padx=4)
        root.wait_window(dlg)
        return result["idx"]

    def install_apo():
        idx = choose_endpoints()
        if not idx:
            return
        dll = resource_path("iso226_apo.dll")
        if not dll:
            messagebox.showerror("Missing file",
                                 "iso226_apo.dll was not found. Build it with apo\\build.bat.")
            return
        status.set("Installing - audio will drop for a moment...")
        root.update_idletasks()
        rc, out = run_ps(["-Action", "Install", "-Endpoints", ",".join(idx), "-Dll", dll])
        tail = "\n".join(out.splitlines()[-12:])
        if rc == 0:
            messagebox.showinfo("Installed", tail or "Done.")
            apply()
        else:
            messagebox.showerror("Install failed", tail or f"exit code {rc}")
        status.set("")

    def uninstall_apo():
        if not messagebox.askyesno("Uninstall", "Remove the filter from all devices and "
                                   "restore the original settings?"):
            return
        status.set("Uninstalling...")
        root.update_idletasks()
        rc, out = run_ps(["-Action", "Uninstall"])
        tail = "\n".join(out.splitlines()[-12:])
        (messagebox.showinfo if rc == 0 else messagebox.showerror)("Uninstall", tail or f"exit code {rc}")
        status.set("")

    bar = tk.Frame(root)
    bar.grid(row=6, column=0, columnspan=3, pady=6)
    if backend == "eapo":
        tk.Button(bar, text="Install / repair Equalizer APO", command=install).pack(side="left", padx=4)
        tk.Button(bar, text="Choose output devices...", command=devices).pack(side="left", padx=4)
    else:
        tk.Button(bar, text="Attach to playback devices...", command=install_apo).pack(side="left", padx=4)
        tk.Button(bar, text="Uninstall", command=uninstall_apo).pack(side="left", padx=4)

    tk.Label(root, textvariable=status, fg="#555").grid(row=7, column=0, columnspan=3, pady=(0, 8))
    apply()

    if backend == "apo" and not apo_installed():
        if messagebox.askyesno("Install loudness filter",
                               "The ISO 226 audio filter isn't installed yet.\n\n"
                               "Choose the playback devices to attach it to now?"):
            install_apo()
    if backend == "eapo" and not eapo_dir():
        if messagebox.askyesno("Equalizer APO needed",
                               "Equalizer APO (the system-wide audio engine this app "
                               "drives) isn't installed.\n\nDownload and install it now? "
                               "On the installer's last page, tick every playback device "
                               "you want covered, then reboot."):
            install()
    root.mainloop()


if __name__ == "__main__":
    if len(sys.argv) >= 2 and sys.argv[1] == "--dump":
        lis = float(sys.argv[2]) if len(sys.argv) > 2 else 60
        rf = float(sys.argv[3]) if len(sys.argv) > 3 else 83
        for f, x in zip(F, compensation(lis, rf, limit=60)):
            print(f"{f:g} {x:.2f}")
    else:
        if os.name == "nt" and not is_admin():
            relaunch_admin()
            sys.exit(0)
        run_gui()
