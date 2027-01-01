"""Export unscaled, lossless decoded WP motion windows to a private JVM replay.
Uses video timestamps and observations only. Does not change the fit/test split.
"""
import argparse
import json
from pathlib import Path
from statistics import mean

import cv2
import numpy as np
from review_pool import load


def extract(receipt, directory, role):
    data = json.loads((directory / (role+'.json')).read_text())
    if data['sha256'] != json.loads(receipt.read_text())['sha256']:
        raise ValueError('different source')
    raw = load(receipt)
    width, height = raw['resolution']
    shots = [s for s in data['shots'] if s.get('path')]
    movie = cv2.VideoCapture(str(receipt.with_suffix('.mp4')))
    folder = directory / 'motion'
    folder.mkdir(mode=0o700, exist_ok=True)
    samples = elapsed = 0
    records = []
    destination = folder / (role+'.bgr')
    try:
        with destination.open('wb') as out:
            for ms in raw['_video_pts']:
                if not movie.grab():
                    raise ValueError('short video')
                hit = [s for s in shots if s['t0'] <= ms <= s['t0']+s['path'][-1][0]]
                if not hit:
                    continue
                shot, = hit
                ok, frame = movie.retrieve()
                if not ok or frame.shape != (height, width, 3):
                    raise ValueError('unexpected dimensions')
                out.write(frame.tobytes())
                records.append([shot['index'], ms, ms-shot['t0']])
    finally:
        movie.release()
    for s in shots:
        row = raw['shot_records'][s['index']-1]
        if not s['exclude'] and row['stroke'].get('cue_continuous'):
            samples += row['stroke']['samples']
            elapsed += row['t_ms']-(row['time_ms']-raw['time_ms'])
    scans = [d['scan_us']/1000 for d in raw['decisions'] if d and d.get('state') == 'TRACK']
    # A sampled decision is not a timestamp for every frame. Do not reconstruct
    # missing phone observations by multiplying by sample_stride.
    print(role, raw['captured_frames'], 'retained TRACK', len(scans),
          'mean scan ms', mean(scans) if scans else None, 'continuous cue samples', samples,
          'shot window ms', elapsed, 'decoded frames', len(records))
    meta = dict(width=width, height=height, frames=records,
                archived_scan_ms=scans, verified_cue_samples=samples, verified_window_ms=elapsed)
    (folder / (role+'.json')).write_text(json.dumps(meta))


def impacts(receipt, directory):
    """Additional challenge windows, for tracking only, never physics labels."""
    raw = load(receipt)
    width, height = raw['resolution']
    if (width, height) != (1024, 576):
        raise ValueError('unsupported recording size')
    shots = [dict(index=i, t0=s['time_ms']-raw['time_ms'], end=s['t_ms'],
                  measured=s['power_action']['measured_pct'], aim=s['power_action'].get('aim_deg'), path=[], object=[])
             for i, s in enumerate(raw['shot_records'], 1)
             if s.get('power_action', {}).get('status') == 'MEASURED' and s.get('stroke')]
    movie = cv2.VideoCapture(str(receipt.with_suffix('.mp4')))
    folder = directory / 'motion'
    folder.mkdir(mode=0o700, exist_ok=True)
    frames = []
    kernel = np.ones((5, 5), np.uint8)

    def disk(mask, minimum):
        stats = cv2.connectedComponentsWithStats(cv2.morphologyEx(mask, cv2.MORPH_OPEN, kernel))[2]
        found = [[(x+119+(w-1)/2-122)*2/779, (y+133+(h-1)/2-136)/389]
                 for x, y, w, h, a in stats[1:] if 15 <= w <= 27 and 15 <= h <= 27 and a > minimum]
        return found[0] if len(found) == 1 else None

    try:
        with (folder / 'impact.bgr').open('wb') as out:
            for ms in raw['_video_pts']:
                if not movie.grab():
                    raise ValueError('short video')
                selected = [s for s in shots if s['t0'] <= ms <= s['end']]
                if not selected:
                    continue
                s, = selected
                ok, frame = movie.retrieve()
                if not ok:
                    raise ValueError('missing frame')
                out.write(frame.tobytes())
                t = ms-s['t0']
                frames.append([s['index'], ms, t])
                roi = frame[133:529, 119:905]
                cue = disk(cv2.inRange(roi, (132, 150, 160), (255, 255, 255)), 195)
                yellow = disk(cv2.inRange(roi, (0, 95, 170), (105, 230, 255)), 105)
                if cue:
                    s['path'].append([t, *cue])
                if yellow:
                    s['object'].append([t, *yellow])
    finally:
        movie.release()
    print('challenge', len(shots), len(frames))
    meta = dict(width=width, height=height, frames=frames, shots=shots)
    (folder / 'impact.json').write_text(json.dumps(meta))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('fit', type=Path)
    parser.add_argument('test', type=Path)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--impact', type=Path)
    args = parser.parse_args()
    if args.impact:
        impacts(args.impact, args.directory)
    for name in ('fit', 'test'):
        extract(getattr(args, name), args.directory, name)
