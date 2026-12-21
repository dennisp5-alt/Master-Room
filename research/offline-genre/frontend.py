"""Standalone research analysis copy - no mastering import, no model included.
Discogs-EffNet reference geometry from published metadata and signal parameters.
Independent math implementation; parity with Essentia must be separately tested.
"""
import numpy as np
from scipy import signal
import math
RATE=16000
FRAME=512
HOP=256
MELS=96
PATCH=128
PATCH_N=(PATCH-1)*HOP+FRAME

def hz_to_mel(x):
    x=np.asarray(x,dtype=np.float64)
    return np.where(x<1000,x/(200/3),15+np.log(np.maximum(x,1000)/1000)/(np.log(6.4)/27))

def mel_to_hz(x):
    x=np.asarray(x,dtype=np.float64)
    return np.where(x<15,x*(200/3),1000*np.exp((x-15)*(np.log(6.4)/27)))

def filterbank():
    f=np.arange(FRAME//2+1,dtype=np.float64)*RATE/FRAME
    edges=mel_to_hz(np.linspace(0,hz_to_mel(8000),MELS+2))
    left,centre,right=edges[:-2,None],edges[1:-1,None],edges[2:,None]
    w=np.maximum(0,np.minimum((f-left)/(centre-left),(right-f)/(right-centre)))
    # Slaney equal area, frequency in Hz. Verify against original reference.
    return w*(2/(right-left))

BANK=filterbank()
WINDOW=np.hanning(FRAME)

def frames(x):
    x=np.asarray(x,dtype=np.float64)
    if x.ndim!=2 or x.shape[1]!=FRAME or not np.isfinite(x).all():raise ValueError("Expected finite 512-sample frames")
    power=np.abs(np.fft.rfft(x*WINDOW[None,:],axis=1))**2
    return np.log10(1+10000*power@BANK.T).astype(np.float32)

def patch(x):
    x=np.asarray(x)
    if x.ndim!=1 or len(x)!=PATCH_N:raise ValueError("Need exactly one full unpadded patch")
    return frames(np.lib.stride_tricks.sliding_window_view(x,FRAME)[::HOP])

def analysis_copy(x,sr):
    """Separate mono copy; phase-loss reported, not 'repaired'."""
    x=np.asarray(x,dtype=np.float64)
    if x.ndim==1:x=x[:,None]
    if x.ndim!=2 or x.shape[1] not in (1,2) or not len(x) or not np.isfinite(x).all() or sr<=0:
        raise ValueError("Invalid finite mono/stereo PCM or sample rate")
    mono=x.mean(axis=1)
    mean_e=np.mean(x*x); mid_e=np.mean(mono*mono)
    mono_loss=float(10*np.log10(max(mid_e,1e-300)/max(mean_e,1e-300)))
    div=math.gcd(int(sr),RATE)
    out=signal.resample_poly(mono,RATE//div,int(sr)//div).astype(np.float32)
    return out,mono_loss

def select(x,max_patches=9):
    """Nine equally distributed time strata; skip non-active/too-short windows.
    A low signal level is not evidence of non-music. Analysis only."""
    if len(x)<PATCH_N or max_patches<1:return [],"too short"
    starts=np.linspace(0,len(x)-PATCH_N,max_patches,dtype=int)
    starts=np.unique(starts)
    rms=np.array([np.sqrt(np.mean(x[s:s+PATCH_N].astype(np.float64)**2)) for s in starts])
    threshold=max(1e-5,rms.max()*10**(-30/20))
    selected=[int(s) for s,r in zip(starts,rms) if r>=threshold]
    return selected, "eligible" if len(selected)>=3 else "insufficient active windows"
