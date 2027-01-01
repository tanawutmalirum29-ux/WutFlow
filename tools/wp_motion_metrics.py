"""Score MotionReplay against independent optical measurements, never forecasts."""
import csv
import json
import math
from pathlib import Path
from statistics import mean, median
import sys


def banks(path, other):
    # A minimum is a measured frame, never the intersection of two fitted rays.
    # Exclude simultaneous proximity to another ball and long evidence gaps.
    found = []
    for i, (t, x, y) in enumerate(path):
        if not i or i == len(path)-1:
            continue
        if t in other and math.dist((x, y), other[t]) < .12:
            continue
        for rail, near in enumerate((x, 2-x, y, 1-y)):
            if near > .064:
                continue

            def distance(p):
                return (p[1], 2-p[1], p[2], 1-p[2])[rail]

            before = next((k for k in range(i-1, -1, -1) if t-path[k][0] >= 125), None)
            after = next((k for k in range(i+1, len(path)) if path[k][0]-t >= 125), None)
            if before is None or after is None:
                continue
            window = path[before:after+1]
            if (min(map(distance, window)) != near or
                    min(distance(window[0]), distance(window[-1]))-near < .012 or
                    max(q[0]-p[0] for p, q in zip(window, window[1:])) > 160 or
                    any(r == rail and abs(ts-t) < 230 for ts, r in found)):
                continue
            found.append((t, rail))
    return found


def evaluate(root, name, mode):
    directory = root / 'motion'
    meta = json.loads((directory / (name+'.json')).read_text())
    data = meta if name == 'impact' else json.loads((root / (name+'.json')).read_text())
    events = json.loads((directory / (name+'-'+mode+'-banks.json')).read_text())
    groups = {}
    with (directory / (name+'-'+mode+'.csv')).open() as f:
        for row in csv.reader(f):
            n, t, ns, local = map(int, row[:4])
            balls = [(int(k), int(label), float(x), float(y))
                     for k, label, x, y in zip(*[iter(row[4:])]*4)]
            groups.setdefault(n, []).append((t, ns/1e6, local, balls))
    assert sum(map(len, groups.values())) == len(meta['frames'])
    for shot in data['shots']:
        idx = shot['index']
        if idx not in groups:
            continue
        rows = groups[idx]
        reference = {t: (x, y) for t, x, y in shot['path']}
        other = {t: (x, y) for t, x, y in shot.get('object', [])}
        marks = banks(shot['path'], other)
        predicted = [(ts, r) for ts, typ, ball, r in events[str(idx)] if typ == 1 and ball == 0]
        matched = 0
        for t, rail in marks:
            hit = min(((abs(ts-t), i) for i, (ts, r) in enumerate(predicted) if rail == r), default=None)
            if hit and hit[0] <= 120:
                matched += 1
                predicted.pop(hit[1])
        miss = missing = yellow_missing = swaps = 0
        error, yellow_error, timing = [], [], []
        active = {}
        for t, ms, local, balls in rows:
            timing.append(ms)
            cue = [b for b in balls if b[1] == 0]
            missing += len(cue) != 1
            if t in reference:
                if len(cue) == 1:
                    error.append(math.dist(cue[0][2:], reference[t]))
                else:
                    miss += 1
            if t in other:
                target = [b for b in balls if b[1] != 0]
                if len(target) == 1:
                    yellow_error.append(math.dist(target[0][2:], other[t]))
                else:
                    yellow_missing += 1
            if t in reference and t in other and math.dist(reference[t], other[t]) > .06:
                for k, label, x, y in balls:
                    near = [i for i, p in enumerate([reference[t], other[t]]) if math.dist((x, y), p) <= .018]
                    if len(near) == 1:
                        if k in active and active[k] != near[0]:
                            swaps += 1
                        active[k] = near[0]
        span = rows[-1][0]-rows[0][0]
        yield dict(clip=name, mode=mode, shot=idx, measured_pct=shot['measured'],
                   angle_deg=shot.get('aim'), source_fps=round((len(rows)-1)*1000/span, 3) if span else None,
                   read_ms_per_frame=round(mean(timing), 5), reader_frames_s=round(1000/mean(timing), 3),
                   cue_mae_h=round(mean(error), 7) if error else None,
                   object_mae_h=round(mean(yellow_error), 7) if yellow_error else None,
                   optical_peaks_ms_rail=' '.join(f'{t}/{r}' for t, r in marks),
                   frames=len(rows), span_ms=rows[-1][0]-rows[0][0], local=sum(r[2] for r in rows),
                   missing_cue=missing, visible_cue=len(reference), missed_visible=miss,
                   cue_abs_h=sum(error), visible_yellow=len(other), missed_yellow=yellow_missing,
                   yellow_abs_h=sum(yellow_error), switches=swaps, optical_banks=len(marks),
                   missed_banks=len(marks)-matched, unmatched_banks=len(predicted), read_ms=sum(timing),
                   timings=timing)


def report(records, title):
    def total(key):
        return sum(r[key] for r in records)

    samples = [x for r in records for x in r['timings']]
    print(title, 'n', len(samples), 'local', total('local'), 'mean/median ms', round(mean(samples), 4),
          round(median(samples), 4), 'read/s', round(1000/mean(samples), 2),
          'source fps', round(1000*(len(samples)-len(records))/total('span_ms'), 2),
          'no cue', total('missing_cue'), 'miss/readable', total('missed_visible'), total('visible_cue'),
          'mae H', round(total('cue_abs_h')/(total('visible_cue')-total('missed_visible')), 6),
          'other miss', total('missed_yellow'), total('visible_yellow'),
          'other mae H', round(total('yellow_abs_h')/max(1, total('visible_yellow')-total('missed_yellow')), 6),
          'ID switches', total('switches'), 'miss/banks', total('missed_banks'), total('optical_banks'),
          'unmatched', total('unmatched_banks'))


def corroborated(root, folder):
    """Independent second fit. No rejected shot or hidden centre can be restored."""
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    if folder.resolve() == root.resolve():
        raise ValueError('use a separate directory for the corroborated replay')
    for name in ('fit', 'test'):
        movie = json.loads((root / (name+'.json')).read_text())
        centres = {}
        with (root / 'motion' / (name+'-local.csv')).open() as src:
            for row in csv.reader(src):
                points = [(float(x), float(y)) for _, label, x, y in zip(*[iter(row[4:])]*4) if label == '0']
                if len(points) == 1:
                    centres[int(row[0]), int(row[1])] = points[0]
        accepted = samples = 0
        for s in movie['shots']:
            if s['exclude']:
                continue
            # Require the original meter, heading, spin and left-control gate
            # AND agreement with the independent optical pass at the same PTS.
            original = s['path']
            path = []
            for t, x, y in original:
                p = centres.get((s['index'], t))
                if p and math.dist((x, y), p) <= .008:
                    path.append([t, *p])
            if (len(path) < 6 or path[0][0] != 0 or path[-1][0] != original[-1][0] or
                    any(q[0]-p[0] > 240 for p, q in zip(path, path[1:]))):
                s['exclude'].append('NO_CROSS_CHECK')
                continue
            accepted += 1
            samples += len(path)
            s['path'] = path
        print('corroborated', name, accepted, samples)
        (folder / (name+'.json')).write_text(json.dumps(movie, allow_nan=False))


if __name__ == '__main__':
    base = Path(sys.argv[1])
    records = []
    for mode in ('full', 'local'):
        runs = []
        for name in ('fit', 'test', 'impact'):
            if not (base / 'motion' / (name+'.json')).is_file():
                continue
            result = list(evaluate(base, name, mode))
            report(result, mode+' '+name)
            runs.extend(result)
        report(runs, mode+' total')
        records.extend(runs)
    with (base / 'WP-motion.csv').open('w', newline='') as out:
        table = csv.DictWriter(out, fieldnames=list(records[0])[:-1], extrasaction='ignore')
        table.writeheader()
        table.writerows(records)
    corroborated(base, base / 'corroborated')
