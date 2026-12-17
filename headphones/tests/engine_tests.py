# Engine tests for the Headphone Virtualiser's C chain (hp_virt.c + pc_loudness.c), through tests/hptool.c.
# python3 engine_tests.py ./hptool   -> prints each check, exits 1 if any fails.
import numpy as np, subprocess, sys, os, tempfile
TOOL = sys.argv[1] if len(sys.argv) > 1 else './hptool'
R = 48000
D = tempfile.mkdtemp()
fails = 0

def run(x, *args):
    fi, fo = os.path.join(D, 'in.f32'), os.path.join(D, 'out.f32')
    x.astype('<f4').tofile(fi)
    subprocess.run([TOOL, fi, fo, str(R), *args], check=True, capture_output=True)
    return np.fromfile(fo, '<f4').reshape(-1, 2)

def check(name, ok, detail):
    global fails
    print(('  ok    ' if ok else '  FAIL  ') + name + ': ' + detail)
    if not ok: fails += 1

def bands(sig, centres):
    f = np.fft.rfftfreq(len(sig), 1 / R); S = np.abs(np.fft.rfft(sig)) ** 2
    return np.array([10 * np.log10(S[(f > c / 2 ** 0.5) & (f < c * 2 ** 0.5)].sum()) for c in centres])

rng = np.random.default_rng(1)
x = (rng.standard_normal((R * 2, 2)) * 0.1).astype(np.float32)
check('everything off is bit-exact', np.array_equal(x, run(x, 'virt=0')), 'virt=0')

n = R * 20
w = rng.standard_normal(n); f = np.fft.rfftfreq(n, 1 / R); W = np.fft.rfft(w); W[1:] /= np.sqrt(f[1:]); W[0] = 0
pink = np.fft.irfft(W, n); pink = pink / np.max(np.abs(pink)) * 0.25
C = [63, 125, 250, 500, 1000, 2000, 4000, 8000]
for room in (0, 1, 2):
    for pct in (0, 70, 100):
        y = run(np.stack([pink, pink], 1), 'virt=1', f'room={room}', f'roompct={pct}')
        d = bands(y[R:, 0], C) - bands(pink[R:], C)
        check(f'centred mono is flat, room {room}, level {pct}%', np.all(np.abs(d) < 2.5),
              ' '.join(f'{v:+.1f}' for v in d) + ' dB (63 Hz-8 kHz octaves, within 2.5)')

y = run(np.stack([pink, 0 * pink], 1), 'virt=1', 'room=1', 'roompct=0')
d = bands(y[R:, 1], [125, 1000, 8000]) - bands(y[R:, 0], [125, 1000, 8000])
check('left speaker: the far ear is shadowed at the top, not the bass', abs(d[0]) < 1 and d[1] < -2 and d[2] < -9,
      ' '.join(f'{v:+.1f}' for v in d) + ' dB at 125 Hz / 1 kHz / 8 kHz')
imp = np.zeros((R, 2), np.float32); imp[1000, 0] = 0.5
y = run(imp, 'virt=1', 'room=1', 'roompct=0')
lag = np.argmax(np.correlate(y[1000:1100, 1], y[1000:1100, 0], 'full')) - 99
check('left speaker: the far ear hears it later', 8 <= lag <= 24, f'{lag} samples ({lag / R * 1000:.2f} ms)')

for room, want in ((0, .3), (1, .5), (2, 1.0)):
    imp = np.zeros((R * 4, 2), np.float32); imp[100, 0] = 0.5
    y = run(imp, 'virt=1', f'room={room}', 'roompct=100')
    blk = 960
    env = np.array([10 * np.log10((y[100 + k * blk:100 + (k + 1) * blk, 0] ** 2).sum() + 1e-30) for k in range(len(y) // blk - 1)])
    st = int(0.08 * R / blk); seg = env[st:]; end = np.argmax(seg < seg[0] - 30) or len(seg)
    rt = -60 / np.polyfit(np.arange(end) * blk / R, seg[:end], 1)[0]
    check(f'room {room} decay time', abs(rt - want) < 0.2 * want, f'RT60 {rt:.2f} s (design {want})')

t = np.arange(R * 2) / R
s40 = (np.sin(2 * np.pi * 40 * t) * 0.1).astype(np.float32); s1k = (np.sin(2 * np.pi * 1000 * t) * 0.1).astype(np.float32)
g40 = 20 * np.log10(np.std(run(np.stack([s40, s40], 1), 'virt=0', 'bass=6')[R:, 0]) / np.std(s40[R:]))
g1k = 20 * np.log10(np.std(run(np.stack([s1k, s1k], 1), 'virt=0', 'bass=6')[R:, 0]) / np.std(s1k[R:]))
check('bass +6 dB', abs(g40 - 6) < 0.5 and abs(g1k) < 0.1, f'{g40:+.2f} dB at 40 Hz, {g1k:+.2f} dB at 1 kHz')

s = (np.sin(2 * np.pi * 60 * t) * 0.99).astype(np.float32)
y = run(np.stack([s, s], 1), 'virt=1', 'room=2', 'roompct=100', 'bass=12', 'loud=1', 'listen=40')
check('limiter: never above -1 dBFS', np.abs(y).max() <= 0.89126 and not np.isnan(y).any(), f'peak {np.abs(y).max():.5f}')

s = (0.3 * np.sin(2 * np.pi * 220 * np.arange(R * 3) / R)).astype(np.float32)
y = run(np.stack([s, s * 0.8], 1), 'virt=0', 'swap=72000')
step = np.abs(np.diff(y[R // 2:, 0])).max()
check('switching on mid-song crossfades (no click)', step < 0.0095, f'largest step {step:.4f} (the sine alone: 0.0086)')

y = run(np.stack([pink, pink * 0.7], 1), 'virt=1', 'room=1', 'vinyl=1', 'vamount=300', 'loud=1', 'listen=50', 'treble=2', 'bass=4')
check('the whole chain runs clean', not np.isnan(y).any() and np.abs(y).max() <= 0.89126, f'peak {np.abs(y).max():.4f}')

# ---- multichannel (5.1 = FL FR FC LFE BL BR, 7.1 adds SL SR)
def mc(nch, chans, sig):
    x = np.zeros((len(sig), nch), np.float32)
    for c in chans: x[:, c] = sig
    return x
def runmc(nch, x, *args):
    fi, fo = os.path.join(D, 'in.f32'), os.path.join(D, 'out.f32')
    x.astype('<f4').tofile(fi)
    subprocess.run([TOOL, fi, fo, str(R), f'ch={nch}', *args], check=True, capture_output=True)
    return np.fromfile(fo, '<f4').reshape(-1, 2)
y = runmc(6, mc(6, [2], pink), 'virt=1', 'room=1', 'roompct=70')
d = bands(y[R:, 0], C) - bands(pink[R:], C)
d = d + 3   # a centre voice sounds like the front pair at -3 dB each
check('5.1 centre channel: flat (3 dB under a phantom centre), the same in both ears', np.all(np.abs(d) < 2.5) and abs(np.std(y[R:, 0]) / np.std(y[R:, 1]) - 1) < 0.02,
      ' '.join(f'{v:+.1f}' for v in d) + ' dB')
fl = runmc(6, mc(6, [0], pink), 'virt=1', 'room=1', 'roompct=0')
for ch, name in ((4, 'left surround'), (5, 'right surround')):
    y = runmc(6, mc(6, [ch], pink), 'virt=1', 'room=1', 'roompct=0')
    near, far = (0, 1) if ch == 4 else (1, 0)
    hf = bands(y[R:, near], [8000])[0] - bands(y[R:, far], [8000])[0]
    tone = (bands(y[R:, 0], C) + bands(y[R:, 1], C)) - (bands(fl[R:, 0], C) + bands(fl[R:, 1], C))
    tone = 10 * np.log10((10 ** (bands(y[R:, 0], C) / 10) + 10 ** (bands(y[R:, 1], C) / 10)) / (10 ** (bands(fl[R:, 0], C) / 10) + 10 ** (bands(fl[R:, 1], C) / 10)))
    check(f'5.1 {name}: on its own side, with the front speakers\' tone', hf > 8 and np.all(np.abs(tone) < 2),
          f'near ear {hf:+.1f} dB at 8 kHz; tone vs front left ' + ' '.join(f'{v:+.1f}' for v in tone))
s40 = (np.sin(2 * np.pi * 40 * np.arange(R * 2) / R) * 0.2).astype(np.float32)
y = runmc(6, mc(6, [3], s40), 'virt=1', 'room=2')
g = 20 * np.log10(np.std(y[R:, 0]) / np.std(s40[R:]))
check('5.1 LFE: to both ears at -3 dB', abs(g + 3) < 0.3 and abs(np.std(y[R:, 0]) - np.std(y[R:, 1])) < 1e-6, f'{g:+.2f} dB')
y = runmc(6, mc(6, [2], s40), 'virt=0')
g = 20 * np.log10(np.std(y[R:, 0]) / np.std(s40[R:]))
check('5.1 with virtualisation off: downmixed (centre at -3 dB each side)', abs(g + 3) < 0.05, f'{g:+.2f} dB')
for ch, near in ((6, 0), (7, 1)):
    y = runmc(8, mc(8, [ch], pink), 'virt=1', 'room=0', 'roompct=50')
    hf = bands(y[R:, near], [8000])[0] - bands(y[R:, 1 - near], [8000])[0]
    check(f'7.1 side {"left" if ch == 6 else "right"}: on its own side', hf > 10 and not np.isnan(y).any(), f'near ear {hf:+.1f} dB at 8 kHz')
x8 = np.stack([pink * (0.3 + 0.1 * k) for k in range(8)], 1)
y = runmc(8, x8, 'virt=1', 'room=2', 'roompct=100', 'vinyl=1', 'loud=1', 'bass=6')
check('7.1 whole chain runs clean', not np.isnan(y).any() and np.abs(y).max() <= 0.89126, f'peak {np.abs(y).max():.4f}')

# vocal enhancement (pc_vocal.c, after the pre-gain): a voice-like tone in the middle is lifted, the same tone at one side isn't
t = np.arange(R * 4) / R
v = (0.05 * (np.sin(2 * np.pi * 1000 * t) + np.sin(2 * np.pi * 3000 * t))).astype(np.float32)
mid = np.stack([v, v], 1)
y0, y1 = run(mid, 'virt=0'), run(mid, 'virt=0', 'vocal=100')
g = bands(y1[R:, 0], [1000, 3000]) - bands(y0[R:, 0], [1000, 3000])
check('vocal 100 %: a voice in the middle is lifted', 8 < g[0] < 11 and 10 < g[1] < 13.5, ' '.join(f'{d:+.1f}' for d in g) + ' dB at 1 and 3 kHz')
check('vocal 0 %: bit-exact', np.array_equal(run(mid, 'virt=0', 'vocal=0'), y0), 'vocal=0')
side = np.stack([v, v * 0], 1)
y0, y1 = run(side, 'virt=0'), run(side, 'virt=0', 'vocal=100')
g = bands(y1[R:, 0], [1000, 3000]) - bands(y0[R:, 0], [1000, 3000])
check('vocal 100 %: sound at one side only left alone', np.all(np.abs(g) < 0.3), ' '.join(f'{d:+.1f}' for d in g) + ' dB')
y0, y1 = runmc(6, mc(6, [2], v), 'virt=1'), runmc(6, mc(6, [2], v), 'virt=1', 'vocal=100')
g = bands(y1[R:, 0], [3000])[0] - bands(y0[R:, 0], [3000])[0]
check('vocal 100 %, 5.1: the centre channel lifted', 10 < g < 13.5, f'{g:+.1f} dB at 3 kHz')

print('ALL PASSED' if fails == 0 else f'{fails} FAILED')
sys.exit(1 if fails else 0)
