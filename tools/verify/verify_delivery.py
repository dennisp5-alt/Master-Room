#!/usr/bin/env python3
"""
Independent check of Master Room delivery files (WAV / FLAC), using none of the engine's code.

Decoding:  libsndfile (soundfile), which uses libFLAC for FLAC, plus Python's own RIFF reader for the WAV
           header. Loudness: pyloudnorm (ITU-R BS.1770-4). True peak: 4x oversampling (scipy polyphase),
           following BS.1770-4 Annex 2.

  python3 verify_delivery.py [--source SRC.wav] [--lufs -14] [--ceiling -1] FILE [FILE ...]

With --source, also checks the sample rate and duration against the original. When a WAV and a FLAC with
the same stem are both given, their decoded samples must be identical.
Exit code 0 when every file passes, 1 otherwise.
"""
import argparse, hashlib, os, struct, sys
import numpy as np
import soundfile as sf
import pyloudnorm as pyln
from scipy.signal import resample_poly


def riff_info(path):
    """Header facts read directly from the RIFF chunks (not through libsndfile)."""
    info = {}
    with open(path, 'rb') as f:
        head = f.read(12)
        if len(head) < 12 or head[:4] not in (b'RIFF', b'RF64') or head[8:12] != b'WAVE':
            return {'error': 'not a RIFF/WAVE file'}
        info['riff_size'] = struct.unpack('<I', head[4:8])[0]
        size = os.path.getsize(path)
        info['riff_size_ok'] = head[:4] == b'RF64' or info['riff_size'] + 8 == size
        while True:
            ch = f.read(8)
            if len(ch) < 8:
                break
            cid, n = ch[:4], struct.unpack('<I', ch[4:8])[0]
            if cid == b'fmt ':
                d = f.read(n)
                fmt, chans, rate, _, align, bits = struct.unpack('<HHIIHH', d[:16])
                if fmt == 0xFFFE and n >= 40:
                    fmt = struct.unpack('<H', d[24:26])[0]
                info.update(fmt_tag=fmt, channels=chans, rate=rate, bits=bits, block_align=align)
            elif cid == b'data':
                info['data_bytes'] = n
                info['data_ok'] = f.tell() + n <= size
                f.seek(n + (n & 1), 1)
            else:
                f.seek(n + (n & 1), 1)
    return info


def true_peak_db(x, rate):
    up = 4 if rate < 96000 else 2
    peak = 0.0
    for c in range(x.shape[1]):
        y = resample_poly(x[:, c], up, 1)
        peak = max(peak, float(np.max(np.abs(y))))
    return 20 * np.log10(max(peak, 1e-12))


def clip_runs(x, thr=0.9999, run=3):
    """Number of places where at least `run` consecutive samples sit at or above `thr` of full scale."""
    n = 0
    for c in range(x.shape[1]):
        a = np.abs(x[:, c]) >= thr
        if not a.any():
            continue
        d = np.diff(np.concatenate(([0], a.astype(np.int8), [0])))
        starts, ends = np.where(d == 1)[0], np.where(d == -1)[0]
        n += int(np.sum((ends - starts) >= run))
    return n


def low_bits_active(path):
    """Share of samples whose lowest 8 bits are non-zero, read as 24-bit integers (0 = padded 16-bit)."""
    x, _ = sf.read(path, dtype='int32', always_2d=True)   # libsndfile left-justifies 24-bit into int32
    v = (x >> 8).astype(np.int64)
    return float(np.mean((v & 0xFF) != 0))


def check(path, args, results):
    r = {'file': os.path.basename(path), 'problems': []}
    with open(path, 'rb') as f:
        r['sha256'] = hashlib.sha256(f.read()).hexdigest()
    try:
        meta = sf.info(path)
    except Exception as e:
        r['problems'].append(f'cannot open: {e}')
        results.append(r); return
    r.update(format=meta.format, subtype=meta.subtype, rate=meta.samplerate, channels=meta.channels,
             frames=meta.frames, seconds=meta.frames / meta.samplerate)
    if meta.subtype != 'PCM_24':
        r['problems'].append(f'not 24-bit PCM ({meta.subtype})')
    if path.lower().endswith('.wav'):
        ri = riff_info(path)
        r['riff'] = ri
        if 'error' in ri: r['problems'].append(ri['error'])
        else:
            if not ri.get('riff_size_ok'): r['problems'].append('RIFF size field does not match the file length')
            if not ri.get('data_ok'): r['problems'].append('data chunk runs past the end of the file')
            if ri.get('bits') != 24: r['problems'].append(f"header says {ri.get('bits')}-bit")
            if ri.get('fmt_tag') != 1: r['problems'].append(f"format tag {ri.get('fmt_tag')} (expected 1 = PCM)")
    x, rate = sf.read(path, dtype='float64', always_2d=True)   # FLAC: libFLAC checks frame CRCs as it decodes
    r['decoded'] = x
    meter = pyln.Meter(rate)
    r['lufs'] = float(meter.integrated_loudness(x))
    r['true_peak_dbtp'] = true_peak_db(x, rate)
    r['sample_peak_dbfs'] = 20 * np.log10(max(float(np.max(np.abs(x))), 1e-12))
    r['clip_runs'] = clip_runs(x)
    r['dc_dbfs'] = 20 * np.log10(max(float(np.max(np.abs(x.mean(0)))), 1e-12))
    r['low_bits_active'] = low_bits_active(path)
    if r['low_bits_active'] < 0.5:
        r['problems'].append(f"only {r['low_bits_active']:.0%} of samples use the low 8 bits (16-bit audio padded to 24?)")
    if args.lufs is not None and abs(r['lufs'] - args.lufs) > args.lufs_tol:
        r['problems'].append(f"loudness {r['lufs']:.2f} LUFS, target {args.lufs} +-{args.lufs_tol}")
    if args.ceiling is not None and r['true_peak_dbtp'] > args.ceiling + 0.05:
        r['problems'].append(f"true peak {r['true_peak_dbtp']:.2f} dBTP above the {args.ceiling} dBTP ceiling")
    if r['clip_runs'] > 0:
        r['problems'].append(f"{r['clip_runs']} runs of 3+ samples at full scale")
    if args.source:
        s = sf.info(args.source)
        if s.samplerate != rate: r['problems'].append(f'sample rate {rate} differs from the source ({s.samplerate})')
        if abs(s.frames - meta.frames) > rate * 0.05:
            r['problems'].append(f'length {meta.frames} frames differs from the source ({s.frames}) by more than 50 ms')
        r['source_rate'], r['source_frames'] = s.samplerate, s.frames
    results.append(r)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('files', nargs='+')
    ap.add_argument('--source')
    ap.add_argument('--lufs', type=float)
    ap.add_argument('--lufs-tol', type=float, default=0.5)
    ap.add_argument('--ceiling', type=float)
    args = ap.parse_args()
    results = []
    for p in args.files:
        check(p, args, results)
    # WAV/FLAC pairs with the same stem must decode to the same samples.
    by_stem = {}
    for r in results:
        if 'decoded' in r: by_stem.setdefault(os.path.splitext(r['file'])[0], []).append(r)
    for stem, rs in by_stem.items():
        if len(rs) == 2:
            a, b = rs[0]['decoded'], rs[1]['decoded']
            same = a.shape == b.shape and np.array_equal(a, b)
            for r in rs:
                r['pair_identical'] = same
                if not same: r['problems'].append('WAV and FLAC samples differ')
    ok = True
    for r in results:
        r.pop('decoded', None)
        status = 'PASS' if not r['problems'] else 'FAIL'
        ok &= status == 'PASS'
        if 'rate' in r:
            print(f"{status}  {r['file']}: {r['format']} {r['subtype']} {r['rate']} Hz {r['channels']} ch {r['seconds']:.2f} s | "
                  f"{r['lufs']:.2f} LUFS, {r['true_peak_dbtp']:.2f} dBTP (sample peak {r['sample_peak_dbfs']:.2f} dBFS), "
                  f"clip runs {r['clip_runs']}, low bits active {r['low_bits_active']:.1%}, DC {r['dc_dbfs']:.0f} dBFS"
                  + (f", WAV=FLAC {'yes' if r['pair_identical'] else 'NO'}" if 'pair_identical' in r else '')
                  + f" | sha256 {r['sha256'][:16]}")
        else:
            print(f"{status}  {r['file']}")
        for p in r['problems']:
            print(f"        - {p}")
    print('ALL DELIVERY FILES PASS' if ok else 'DELIVERY CHECK FAILED')
    sys.exit(0 if ok else 1)


if __name__ == '__main__':
    main()
