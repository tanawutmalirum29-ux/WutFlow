"""Extract private WP observations for GridReplayTest. No network or forecast labels."""
import argparse
from collections import Counter
import json
import math
from pathlib import Path
from statistics import median

import cv2
import numpy as np

from review_pool import load


def pixels(movie, pts):
    """Calibrated 1024x576 WP editor only. Ignore overlaid guide strokes."""
    cap = cv2.VideoCapture(str(movie))
    kernel = np.ones((5, 5), np.uint8)
    try:
        for t in pts:
            ok, frame = cap.read()
            if not ok:
                raise ValueError('missing MP4 frame')
            white = cv2.inRange(frame[133:529, 119:905], (132, 150, 160), (255, 255, 255))
            stats = cv2.connectedComponentsWithStats(cv2.morphologyEx(white, cv2.MORPH_OPEN, kernel))[2]
            balls = [(float(x+119+(w-1)/2), float(y+133+(h-1)/2), (w+h)/4)
                     for x, y, w, h, area in stats[1:] if 15 <= w <= 27 and 15 <= h <= 27 and area > 195]
            patch = frame[178:483, 39:44].astype(int)
            ys = np.where(((patch.min(axis=2) > 157) & (np.ptp(patch, axis=2) < 60)).sum(axis=1) >= 3)[0]+178
            rails = frame[[230, 280, 340, 390, 443], :, :][:, [34, 47], 2]
            tip = float(np.mean(ys[:6])) if len(ys) >= 3 else -1
            yield t, balls[0] if len(balls) == 1 else None, tip, float(np.median(rails))
        if cap.read()[0]:
            raise ValueError('extra MP4 frame')
    finally:
        cap.release()


def cloth(d):
    return tuple(round(x*y) for x, y in zip(d['table'], [1024, 576]*2))


def measure(o, shot, frames):
    t = shot.get('time_ms', 0)-o['time_ms']
    e = shot['t_ms']
    a = shot.get('power_action', {})
    row = dict(end_ms=e, command=a.get('target_pct'), measured=a.get('measured_pct'), aim=a.get('aim_deg'))
    reasons = []
    row['exclude'] = reasons
    if not shot.get('stroke'):
        reasons.append('NO_STROKE')
        return row
    if shot['failed_cases'] != 'none' or not shot['stroke'].get('cue_continuous'):
        reasons.append('UNCERTAIN')
    if (a.get('status') != 'MEASURED' or a.get('samples', 0) < 2 or
            not 10 <= a.get('measured_pct', 0) <= 100 or row['aim'] is None):
        reasons.append('NO_METER')
    d = shot.get('actual_results', {})
    balls = d.get('balls', [])
    if (len(balls) != 1 or balls[0][0] != 0 or balls[0][4] < .74 or
            cloth(d) != (122, 136, 901, 525) or len(d['holes']) != 6):
        reasons.append('TABLE_OR_CUE')
        return row
    _, u, v, radius, _ = balls[0]
    row.update(radius=radius, holes=d['holes'], spin=d.get('spin'))
    plate = [f for f in frames if t-550 <= f[0] <= t+180 and f[2] > 205 and f[3] > 90]
    # No ball-stillness fallback. Require disappearance and two dim-rail rest readings.
    rests = [f for f in frames if e-650 <= f[0] <= e+1750 and 188 < f[2] < 197 and 35 <= f[3] <= 76]
    if len(plate) < 2 or not plate[-1][1] or abs(plate[-2][2]-plate[-1][2]) > 3:
        reasons.append('NO_PLATEAU')
        return row
    start = plate[-1]
    row['tip_pct'] = (start[2]-192.5)*100/263
    if abs(row['tip_pct']-(row['measured'] or 0)) > 3 and row['measured'] is not None:
        reasons.append('POWER_DISAGREES')
    if (len(rests) < 2 or rests[1][0]-rests[0][0] > 240 or not rests[0][1] or
            not any(start[0] < f[0] < rests[0][0] and f[2] < 0 and f[3] < 35 for f in frames)):
        reasons.append('NO_REST_OR_ENDPOINT')
        return row
    end = rests[0]
    path = [[ms-start[0], (b[0]-122)*2/779, (b[1]-136)/389]
            for ms, b, *_ in frames if start[0] <= ms <= end[0] and b]
    if len(path) < 6:
        reasons.append('SHORT')
        return row
    _, x, y = path[0]
    _, x1, y1 = next((p for p in path if p[0] >= 135), path[-1])
    angle = math.degrees(math.atan2(y1-y, x1-x)) % 360
    gap = max(q[0]-p[0] for p, q in zip(path, path[1:]))
    row.update(t0=start[0], gap_ms=gap, first_ms=path[1][0], path=path, heading=angle,
               radius_px=median(b[2] for ms, b, *_ in frames if start[0] < ms < end[0] and b))
    if gap > 240 or path[1][0] > 180:
        reasons.append('GAP')
    if math.dist(path[-1][1:], [u*2, v]) > .018:
        reasons.append('STOP_DISAGREES')
    if row['aim'] is not None and abs((angle-row['aim']+180) % 360-180) > 3:
        reasons.append('ANGLE_DISAGREES')
    if abs(row['radius_px']-radius*389) > 1.5:
        reasons.append('RADIUS')
    return row


def extract(receipt, role):
    o = load(receipt)
    common = Counter(cloth(d) for _, d in o['frames'] if d).most_common(1)
    if o['resolution'] != [1024, 576] or not common or common[0][0] != (122, 136, 901, 525):
        raise ValueError('unsupported calibration')
    survey = o['capture_settings'].get('board_survey')
    if role == 'fit' and (not survey or not survey['complete'] or tuple(survey['cloth_px']) != common[0][0]):
        raise ValueError('training requires complete real board survey')
    # Before 1.2.14 there was no diamond report. Use the median of six-mouth
    # detections on the same cloth, never a pocket inferred from a rebound.
    if survey is None:
        samples = [d['holes'] for _, d in o['frames'] if d and cloth(d) == common[0][0] and len(d['holes']) == 6]
        if len(samples) < 3:
            raise ValueError('insufficient geometry')
        survey = dict(pockets_uv=np.median(samples, axis=0).tolist(), measured_count=0)
    frames = list(pixels(receipt.with_suffix('.mp4'), o['_video_pts']))
    rows = [dict(index=i, **measure(o, shot, frames)) for i, shot in enumerate(o['shot_records'], 1)]
    for row in rows:
        if role == 'fit' and not row['exclude'] and row.get('spin') != [0, 0]:
            row['exclude'].append('UNVERIFIED_SPIN')
    print(role, len(rows), Counter(reason for row in rows for reason in row['exclude'] or ['OK']))
    return dict(role=role, sha256=json.loads(receipt.read_text())['sha256'], model=o['model_versions'],
                survey=survey, shots=rows)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('fit', type=Path)
    parser.add_argument('test', type=Path)
    parser.add_argument('out', type=Path)
    args = parser.parse_args()
    cv2.setNumThreads(1)
    args.out.mkdir(mode=0o700, parents=True, exist_ok=True)
    sources = {name: json.loads(path.read_text()) for name, path in [('fit', args.fit), ('test', args.test)]}
    for key in ['id', 'sha256', 'trace_sha256']:
        if sources['fit'][key] == sources['test'][key]:
            raise ValueError('overlapping clips')
    for name in ['fit', 'test']:
        data = extract(getattr(args, name), name)
        (args.out/(name+'.json')).write_text(json.dumps(data, allow_nan=False))
