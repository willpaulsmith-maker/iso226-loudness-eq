# Deconvolve Impulcifer's demo sweep recordings (MIT, Jaakko Pasanen) into a 14-channel HeSuVi-order BRIR WAV.
# Usage: make_brir.py <impulcifer data dir> <out.wav>
import sys, numpy as np, soundfile as sf
d, out = sys.argv[1], sys.argv[2]
fs = 48000
sweep, _ = sf.read(d + '/sweep-6.15s-48000Hz-32bit-2.93Hz-24000Hz.wav')
GAP = 96000                       # 2 s of silence before each sweep
STEP = GAP + len(sweep)           # segment length
files = {'FL,FR.wav': ['FL', 'FR'], 'FC.wav': ['FC'], 'BL,SL.wav': ['BL', 'SL'], 'SR,BR.wav': ['SR', 'BR']}
LEN = int(0.5 * fs)               # kept length
irs = {}
for fn, spk in files.items():
    rec, _ = sf.read(d + '/demo/' + fn)
    n = 1 << int(np.ceil(np.log2(len(rec) + len(sweep))))
    S = np.fft.rfft(sweep, n)
    f = np.fft.rfftfreq(n, 1 / fs)
    reg = np.where((f > 15) & (f < 23500), 1e-6, 1e2) * np.max(np.abs(S)) ** 2
    inv = np.conj(S) / (np.abs(S) ** 2 + reg)
    for ear in range(2):
        h = np.fft.irfft(np.fft.rfft(rec[:, ear], n) * inv, n)
        for k, sp in enumerate(spk):
            irs[(sp, ear)] = h[GAP + k * STEP - 2400: GAP + k * STEP + 2 * fs].copy()
# per speaker: the earlier ear's onset (first sample within 20 dB of that ear's peak) at 1 ms; keep the ITD
out_ir = {}
for sp in ['FL', 'FR', 'FC', 'BL', 'BR', 'SL', 'SR']:
    on = []
    for ear in range(2):
        h = irs[(sp, ear)]
        pk = np.max(np.abs(h))
        on.append(np.nonzero(np.abs(h) > pk * 0.1)[0][0])
    start = min(on) - int(0.001 * fs) - 24   # a few samples more: the rise starts before the threshold
    for ear in range(2):
        out_ir[(sp, ear)] = irs[(sp, ear)][start: start + LEN]
    print(sp, 'onsets', on, 'itd us', round((on[1] - on[0]) / fs * 1e6))
# levels: each speaker's direct sound (first 4 ms after onset, both ears) at FL's
def direct_e(sp):
    return sum(np.sum(out_ir[(sp, e)][:int(0.005 * fs)] ** 2) for e in range(2))
ref = direct_e('FL')
for sp in ['FR', 'FC', 'BL', 'BR', 'SL', 'SR']:
    g = np.sqrt(ref / direct_e(sp))
    print(sp, 'gain dB', round(20 * np.log10(g), 2))
    for e in range(2): out_ir[(sp, e)] *= g
# fade the last 100 ms
fade = 0.5 + 0.5 * np.cos(np.linspace(0, np.pi, int(0.1 * fs)))
for k in out_ir: out_ir[k][-len(fade):] *= fade
order = ['FL-left', 'FL-right', 'SL-left', 'SL-right', 'BL-left', 'BL-right', 'FC-left', 'FR-right',
         'FR-left', 'SR-right', 'SR-left', 'BR-right', 'BR-left', 'FC-right']
data = np.stack([out_ir[(t.split('-')[0], 0 if t.endswith('left') else 1)] for t in order], axis=1)
data /= np.max(np.abs(data)) * 1.05
sf.write(out, data.astype(np.float32), fs, subtype='FLOAT')
# tail level check
for sp in ['FL', 'BL']:
    h = out_ir[(sp, 0)]
    e = np.cumsum(h[::-1] ** 2)[::-1]; db = 10 * np.log10(e / e[0])
    print(sp, 'decay at 100/200/300 ms', [round(db[int(t * fs)], 1) for t in (0.1, 0.2, 0.3)])
