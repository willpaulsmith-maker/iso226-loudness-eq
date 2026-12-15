# BRIR room model tests (hp_brir.c + hp_virt.c's measured model), through tests/hptool.c.
# python3 brir_tests.py ./hptool <14-channel float BRIR WAV>   -> prints each check, exits 1 if any fails.
import numpy as np, subprocess, sys, os, tempfile
T = sys.argv[1] if len(sys.argv) > 1 else './hptool'
WAV = sys.argv[2] if len(sys.argv) > 2 else 'player/app/src/main/assets/brir/measured-room.wav'
D = tempfile.mkdtemp()
fs = 48000

def read_wav(p):   # float32 WAV (the built-in set)
    b = open(p, 'rb').read()
    i, ch, data = 12, 0, None
    while i < len(b):
        cid, n = b[i:i + 4], int.from_bytes(b[i + 4:i + 8], 'little')
        if cid == b'fmt ': ch = int.from_bytes(b[i + 10:i + 12], 'little')
        if cid == b'data': data = np.frombuffer(b[i + 8:i + 8 + n], '<f4').reshape(-1, ch)
        i += 8 + n + (n & 1)
    return data
brir = read_wav(WAV)
B14 = os.path.join(D, 'room14.f32')
brir.astype('<f4').tofile(B14)
O=['FL-left','FL-right','SL-left','SL-right','BL-left','BL-right','FC-left','FR-right','FR-left','SR-right','SR-left','BR-right','BR-left','FC-right']
def ir(sp,e): return brir[:,O.index(sp+'-'+('left' if e==0 else 'right'))]
def run(x,ch,rate=48000,**kw):
    fi, fo = os.path.join(D, 'in.f32'), os.path.join(D, 'out.f32')
    x.astype('<f4').tofile(fi)
    a=[T,fi,fo,str(rate),'ch=%d'%ch,'brir='+B14,'model=1','loud=0']+['%s=%s'%(k,v) for k,v in kw.items()]
    r=subprocess.run(a,capture_output=True,text=True)
    if r.returncode: print(r.stderr); sys.exit(1)
    return np.fromfile(fo,'<f4').reshape(-1,2), r.stderr.strip().split('\n')[-1]
ok=True
def check(name,c):
    global ok; print(('PASS ' if c else 'FAIL ')+name); ok&=bool(c)
# 1. impulse in FL (stereo) -> FL's BRIR, 1024 late, at a constant gain
x=np.zeros((48000,2)); x[10000,0]=0.5
y,_=run(x,2,beq=0,roompct=100)
for e in range(2):
    seg=y[10000+1024:10000+1024+20000,e]; ref=ir('FL',e)[:20000]
    g=np.dot(seg,ref)/np.dot(ref,ref); res=np.max(np.abs(seg-g*ref))/np.max(np.abs(seg))
    print(' ear',e,'gain',g,'residual',res)
    check('FL impulse -> FL BRIR at ear %d'%e, res<1e-3)
    if e==0: g0=g
check('same gain both ears', abs(g-g0)/g0<1e-3)
# 2. 5.1: each channel to its speaker (5.1 back surrounds at 110 -> SL/SR, nearest)
names={0:'FL',1:'FR',2:'FC',4:'SL',5:'SR'}
for c,sp in names.items():
    x=np.zeros((30000,6)); x[10000,c]=0.5
    y,_=run(x,6,beq=0,roompct=100)
    seg=y[11024:11024+8000,0]; ref=ir(sp,0)[:8000]; g2=np.dot(seg,ref)/np.dot(ref,ref)
    check('5.1 channel %d -> %s (gain %.4f)'%(c,sp,g2), np.max(np.abs(seg-g2*ref))/np.max(np.abs(seg))<1e-3 and abs(g2-g0)/g0<1e-3)
x=np.zeros((20000,6)); x[1000,3]=0.5
y,_=run(x,6,beq=0); check('LFE: both ears, 0.7071, 1024 late', abs(y[2024,0]-0.5*0.7071)<1e-5 and abs(y[2024,1]-0.5*0.7071)<1e-5 and np.max(np.abs(y[:2024]))<1e-6)
# 7.1: sides 90 -> SL, backs 135 -> BL
for c,sp in {4:'BL',6:'SL'}.items():
    x=np.zeros((30000,8)); x[10000,c]=0.5
    y,_=run(x,8,beq=0,roompct=100); seg=y[11024:11024+8000,0]; ref=ir(sp,0)[:8000]; g2=np.dot(seg,ref)/np.dot(ref,ref)
    check('7.1 channel %d -> %s'%(c,sp), np.max(np.abs(seg-g2*ref))/np.max(np.abs(seg))<1e-3)
# 3. room 0: nothing after the direct sound
x=np.zeros((48000,2)); x[10000,0]=0.5
y,_=run(x,2,beq=0,roompct=0)
on=np.argmax(np.abs(y[:,0])>0.1*np.max(np.abs(y[:,0])))
tail=np.max(np.abs(y[on+int(0.006*fs):,:])); check('room 0: tail %.2e after 6 ms'%tail, tail<1e-6)
y50,_=run(x,2,beq=0,roompct=50)
y100,_=run(x,2,beq=0,roompct=100)
rt=lambda y: np.sum(y[on+400:,0]**2)/np.sum(y[on-50:on+100,0]**2)
r=rt(y50)/rt(y100); check('room 50: tail against the direct sound x0.25 (%.3f)'%r, abs(r-0.25)<0.02)
# 4. level / flatness: centred mono pink noise
rng=np.random.default_rng(1); n=48000*8
w=np.fft.irfft(np.fft.rfft(rng.standard_normal(n))/np.sqrt(np.maximum(np.fft.rfftfreq(n,1/fs),10)),n); w*=0.1/np.std(w)
x=np.stack([w,w],1)
def bands(sig):
    S=np.abs(np.fft.rfft(sig))**2; f=np.fft.rfftfreq(len(sig),1/fs); out=[]
    for fc in [63,125,250,500,1000,2000,4000,8000,12500]:
        m=(f>fc/2**(1/6))&(f<fc*2**(1/6)); out.append(10*np.log10(S[m].mean()))
    return np.array(out)
ref_b=bands(w[48000:])
for beq in (1,0):
    y,_=run(x,2,beq=beq,roompct=100)
    d=(bands(y[48000+1024:,0])+bands(y[48000+1024:,1]))/2-ref_b[:len(bands(y[48000+1024:,0]))]
    print(' beq',beq,'1/3-oct deviation dB',np.round(d,1))
    lvl=np.mean(d[2:5])
    check('beq %d: mids level %.2f dB'%(beq,lvl), abs(lvl)<1.5)
    if beq: check('beq 1: flat within 3 dB 125 Hz-12.5 kHz (the room\'s own 63 Hz dip stays)', np.max(np.abs(d[1:]))<3)
# 5. 44.1 kHz and 96 kHz: loads, sensible level
for rate in (44100,96000):
    x2=np.stack([w,w],1)
    y,_=run(x2,2,rate=rate,beq=1); lat=1024 if rate<50000 else 2048
    lv=10*np.log10(np.mean(y[rate:,0]**2)/np.mean(w[rate:]**2))
    check('rate %d: level %.2f dB'%(rate,lv), abs(lv)<2.5 and np.all(np.isfinite(y)))
# 6. model swap both ways: no step bigger than the signal's own
t=np.arange(48000*3)/fs; s1=0.3*np.sin(2*np.pi*440*t); x=np.stack([s1,s1],1)
y,_=run(x,2,beq=1,mswap=48000)
dy=np.max(np.abs(np.diff(y[40000:,0]))); dref=np.max(np.abs(np.diff(y[100000:,0])))
check('modelled -> BRIR crossfade: max step %.3f vs steady %.3f'%(dy,dref), dy<2*dref and np.all(np.isfinite(y)))
# 7. CPU
for ch,rate in ((2,48000),(6,48000),(8,48000),(6,96000),(8,96000)):
    x=rng.standard_normal((rate*5,ch)).astype(np.float32)*0.1
    _,msg=run(x,ch,rate=rate,beq=1); print(' cpu ch %d rate %d: %s'%(ch,rate,msg))
print('ALL PASSED' if ok else 'SOME FAILED')
sys.exit(0 if ok else 1)
