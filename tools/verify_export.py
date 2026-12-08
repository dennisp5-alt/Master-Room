#!/usr/bin/env python3
"""v0.9: compares Master Room's own reopened-file measurements (export-check.csv) with ffmpeg/ffprobe.
Exit 1 on any disagreement beyond tolerance. Usage: verify_export.py <folder>"""
import csv, json, re, subprocess, sys, os
d = sys.argv[1]; bad = 0
def meter(p):
    o = subprocess.run(['ffmpeg','-hide_banner','-nostats','-i',p,'-af','ebur128=peak=true:framelog=quiet','-f','null','-'],capture_output=True,text=True).stderr
    return float(re.search(r'I:\s+(-?[\d.]+) LUFS',o).group(1)), float(re.search(r'Peak:\s+(-?[\d.]+) dBFS',o).group(1))
for row in csv.DictReader(open(os.path.join(d,'export-check.csv'))):
    p = os.path.join(d,row['file'])
    s = json.loads(subprocess.run(['ffprobe','-v','error','-show_streams','-of','json',p],capture_output=True,text=True).stdout)['streams'][0]
    bits = int(s.get('bits_per_raw_sample') or s.get('bits_per_sample') or 0); rate = int(s['sample_rate'])
    lufs, tp = meter(p)
    flac_ok = subprocess.run(['flac','-t','-s',p]).returncode == 0 if p.endswith('.flac') and subprocess.run(['which','flac'],capture_output=True).returncode == 0 else None
    probs = []
    if bits != int(row['bits']): probs.append(f"bits {bits} vs {row['bits']}")
    if rate != int(row['rate']): probs.append(f"rate {rate} vs {row['rate']}")
    if abs(lufs-float(row['lufs'])) > 0.1: probs.append(f"LUFS {lufs} vs {row['lufs']}")
    if abs(tp-float(row['true_peak_db'])) > 0.3: probs.append(f"true peak {tp} vs {row['true_peak_db']}")
    if row['ok'] != 'true': probs.append('Master Room check not ok')
    if flac_ok is False: probs.append('flac -t failed')
    bad += bool(probs)
    print(f"{'FAIL' if probs else 'PASS'} {row['file']}: ffmpeg {lufs:.2f} LUFS {tp:.2f} dBTP, {bits}-bit {rate} Hz; Master Room {float(row['lufs']):.2f} LUFS {float(row['true_peak_db']):.2f} dBTP, PCM diffs {row['pcm_differences']}{'' if flac_ok is None else ', flac -t ok' if flac_ok else ''} {'; '.join(probs)}")
print('ALL EXPORTS AGREE WITH FFMPEG' if not bad else f'{bad} EXPORT(S) DISAGREE'); sys.exit(1 if bad else 0)
