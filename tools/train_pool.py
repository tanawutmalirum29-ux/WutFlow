#!/usr/bin/env python3
"""Fit WP parameters from private, validated batches. Never pushes a model."""
import argparse
import collections
import hashlib
import json
import math
import os
from pathlib import Path
import re
import statistics
import struct
import subprocess
import sys
import zlib

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'learning-relay'))
from video_publish import gh, private_repo, REPO

BASELINE = dict(game_id='pool', schema=1, version='1.0.0', coefficients=[2.1, .59, .78, .91, .095])
NAMES = ('speed', 'drag', 'cushion', 'restitution', 'spin')
RANGES = ((1, 3), (.25, 1.2), (.5, 1), (.65, 1), (0, .25))


def verify(raw, digest):
    if not 0 < len(raw) <= 1_400_000 or hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError('pool digest or length')
    payload = json.loads(raw)
    if 'settings' in payload:
        if (set(payload) != {'schema', 'settings', 'events', 'recording_offset_ms', 'dropped_events'}
                or payload['recording_offset_ms'] != 0 or payload['schema'] != 1
                or payload['settings'] != {'game_id': 'pool', 'mode': 'POOL_REPLAY'}
                or payload.get('dropped_events') != 0 or len(raw) > 220*1024
                or not isinstance(payload['events'], list)
                or any(not isinstance(e, dict) or set(e) != {'type', 'plot', 'data', 't_ms'}
                       or not isinstance(e['data'], dict)
                       or e['type'] != ('pool_screen' if e['data'].get('source') == 'screen' else 'pool_replay')
                       or (e['type'] == 'pool_screen' and len(payload['events']) != 1)
                       or e['plot'] is not None or e['t_ms'] != i*1500
                       for i, e in enumerate(payload['events']))):
            raise ValueError('not a complete WP trace')
        payload = dict(game_id='pool', schema=1, confirmed=True, records=[e['data'] for e in payload['events']])
    # The original video receiver is shared and intentionally game agnostic.
    # Strictly validate WP schema on the curator machine before reading paths.
    checked = subprocess.run(['node', '--input-type=module', '-e',
                    'import {validatePool} from "./validate_pool.mjs";'
                    'import {readFileSync} from "node:fs"; validatePool(readFileSync(0));'],
                   input=json.dumps(payload, allow_nan=False, separators=(',', ':')).encode(),
                   cwd=ROOT/'tools', timeout=15, check=False, capture_output=True)
    if checked.returncode:
        raise ValueError('invalid WP records')
    return payload


def download(tag, folder, trace_sha=None):
    if not re.fullmatch(r'(?:wp-)?recordings-\d{4}-(0[1-9]|1[0-2])', tag):
        raise ValueError('expected wp-recordings-YYYY-MM or legacy recordings-YYYY-MM')
    if trace_sha and not re.fullmatch('[a-f0-9]{64}', trace_sha):
        raise ValueError('expected full SHA-256')
    private_repo()
    release = json.loads(gh('api', f'repos/{REPO}/releases/tags/{tag}').stdout)
    assets = gh('api', '--paginate', f"repos/{REPO}/releases/{release['id']}/assets?per_page=100",
                '--jq', '.[] | @json').stdout.splitlines()
    folder.mkdir(parents=True, exist_ok=True)
    for line in assets:
        asset = json.loads(line)
        match = re.fullmatch(r'WutFlow-[0-9a-f]{32}-([0-9a-f]{16})[.]json', asset['name'])
        if not match or asset['size'] > 220*1024 or (trace_sha and not trace_sha.startswith(match[1])):
            continue
        data = subprocess.run(['gh', 'api', '-H', 'Accept: application/octet-stream',
                               f"repos/{REPO}/releases/assets/{int(asset['id'])}"],
                              capture_output=True, timeout=60, check=True).stdout
        digest = hashlib.sha256(data).hexdigest()
        if ((trace_sha and digest != trace_sha) or not digest.startswith(match[1])
                or asset.get('digest') not in (None, 'sha256:'+digest)):
            raise ValueError('sidecar checksum')
        header = json.loads(data)
        if not isinstance(header.get('settings'), dict) or header['settings'].get('game_id') != 'pool':
            continue
        verify(data, digest)
        target = folder/('pool-'+digest+'.json')
        if not target.exists():
            with target.open('xb') as stored:
                stored.write(data)
        elif target.is_symlink() or target.read_bytes() != data:
            raise ValueError('different local copy')
    if trace_sha and not (folder/('pool-'+trace_sha+'.json')).is_file():
        raise ValueError('requested WP trace not found')


def validated_model(m):
    # Legacy fitter remains five-coefficient-only. New reports retain full
    # formula parameters, but cannot be used as legacy training candidates.
    if (set(m) != set(BASELINE) or m['game_id'] != 'pool' or m['schema'] != 1
            or not re.fullmatch(r'\d{1,5}\.\d{1,5}\.\d{1,5}', m['version'])
            or len(m['coefficients']) != len(NAMES)
            or not all(type(x) in (float, int) and lo <= x <= hi for x, (lo, hi) in zip(m['coefficients'], RANGES))):
        raise ValueError('WP legacy fit requires schema 1 model; use explicit formula calibration for schema 2')
    return m


def write(path, payload):
    path.parent.mkdir(exist_ok=True, parents=True)
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2, allow_nan=False) + '\n')


def png(path, rle):
    """Decode only the validated simulator palette and bounded dimensions."""
    width, height = rle[:2]
    assert (width, height) == (324, 180)
    rgb = b''.join(color.to_bytes(3, 'big') * count for count, color in zip(rle[2::2], rle[3::2]))
    if len(rgb) != 3 * width * height:
        raise ValueError('invalid simulator image')
    rows = b''.join(b'\0' + rgb[i:i+3*width] for i in range(0, len(rgb), 3*width))

    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind+data))
    path.parent.mkdir(exist_ok=True, parents=True)
    path.write_bytes(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0))
                     + chunk(b'IDAT', zlib.compress(rows)) + chunk(b'IEND', b''))


def features(row):
    """Recover parameters only where the necessary physical evidence exists."""
    s = row['trajectories'][0]
    a = s['actual_results']
    _, power, side, top = s['shot']
    path = [p for p in a['path'] if p[1] == 0]
    if not path or power <= .02 or not a['stopped'] or path[0][0] != 0:
        return {}
    vx, vy = path[0][-2:]
    initial = math.hypot(vx, vy)
    values = {'speed': initial / power}
    first = next((p for p in path if p[0] == 50), None)
    if first and not any(e[0] <= 50 for e in a['events']):
        x, y = first[-2:]
        if side == top == 0 and math.hypot(x, y) > .02:
            values['drag'] = (initial - math.hypot(x, y)) / .05
        if abs(side) > .15:
            values['spin'] = math.atan2(vx*y-vy*x, vx*x+vy*y) / (.05*side*.97)
    for i, event in enumerate(a['events']):
        _, kind, ball, other, px, py, ix, iy, ox, oy = event
        if kind == 1 and 'cushion' not in values:
            before, after = (ix, ox) if other < 2 else (iy, oy)
            if abs(before) > .05:
                values['cushion'] = abs(after/before)
        if i == 0 and kind == 0 and ball == 0 and side == top == 0:
            target = next((b for b in s['start'] if b[0] == other), None)
            if target:
                nx, ny = (target[1]-px)*2, target[2]-py
                incoming = ix*nx + iy*ny
                if incoming > .001:
                    values['restitution'] = 1 - 2*(ox*nx+oy*ny) / incoming
    return {key: v for key, v in values.items() if RANGES[NAMES.index(key)][0] <= v <= RANGES[NAMES.index(key)][1]}


def eligible(row):
    # Early clients set usable on failed lessons too. Verify the evidence.
    if (row['source'] != 'simulator' or 'review_of' in row or row.get('usable') is not True
            or row.get('passed') is not True or row.get('failed_cases') != 'none'
            or row['hits'] != row['expected'] or row['errors']['impacts'] or row['errors']['pockets']):
        return False
    d = row.get('observations')
    if (not d or d['confidence'] < .74 or len(d['holes']) != 6 or len(d['balls']) != row['expected']
            or any(b[0] < 0 or b[4] < .74 for b in d['balls'])
            or len({b[0] for b in d['balls']}) != row['expected']):
        return False
    return all(s[name]['stopped'] for s in row['trajectories'] for name in ('predictions', 'actual_results'))


def fit(rows, old, version):
    # Group replays with the same initial conditions before splitting.
    groups = {}
    for row in rows:
        if not eligible(row):
            continue
        shot = row['trajectories'][0]
        key = hashlib.sha256(json.dumps([shot['start'], shot['shot']]).encode()).hexdigest()
        evidence = features(row)
        if evidence:
            groups.setdefault(key, evidence)
    ordered = [groups[k] for k in sorted(groups)]
    training = [s for i, s in enumerate(ordered) if i % 4]
    validation = ordered[::4]
    data = {}
    new = []
    for name, prior in zip(NAMES, old['coefficients']):
        train = [r[name] for r in training if name in r]
        test = [r[name] for r in validation if name in r]
        # Keep the previous value when no disjoint evidence is available.
        value = round(statistics.median(train), 5) if train and test else prior
        new.append(value)

        def mae(k):
            return statistics.mean(abs(k-x) for x in test) if test else None
        data[name] = dict(train=len(train), holdout=len(test), old_mae=mae(prior), new_mae=mae(value))
    tested = [v for v in data.values() if v['holdout']]
    passed = (len(validation) >= 2 and len(training) >= 3 and version != old['version']
              and all(v['new_mae'] <= v['old_mae'] for v in tested)
              and any(v['new_mae'] < v['old_mae'] for v in tested))
    candidate = validated_model(dict(old, version=version, coefficients=new))
    return candidate, dict(previous=old['version'], candidate=version, train_groups=len(training),
                           holdout_groups=len(validation), parameters=data, passed=passed)


def process(folder, output, old, version):
    if output.exists() and any(output.iterdir()):
        raise ValueError('choose an empty output directory to preserve earlier models')
    rows = {}
    for file in sorted(folder.glob('*.json')):
        if file.is_symlink() or file.stat().st_size > 1_400_000:
            raise ValueError('invalid private input file')
        raw = file.read_bytes()
        digest = hashlib.sha256(raw).hexdigest()
        if file.name.startswith('pool-') and file.name != 'pool-' + digest + '.json':
            raise ValueError('private asset digest mismatch')
        for r in verify(raw, digest)['records']:
            if rows.setdefault(r['id'], r) != r:
                raise ValueError('same experiment id with conflicting payloads')
    if not rows:
        raise ValueError('no WP batches')
    output.mkdir(parents=True, exist_ok=True)
    frame_issues = collections.Counter()
    missing_frames = 0
    screen_frames = 0
    for key, row in rows.items():
        if row['source'] == 'screen':
            screen_frames += row.get('captured_frames',len(row['frames']))
            missing_frames += row.get('unreadable_frames',sum(frame[1] is None for frame in row['frames']))
            frame_issues.update(row.get('frame_issues') or (audit[0] for audit in row.get('diagnostics', [])))
            write(output/'observations'/(key+'.json'), dict(time_ms=row['time_ms'], frames=row['frames'],
                  resolution=row['resolution'], usable=False, session_id=row.get('session_id'),
                  part=row.get('part'), diagnostics=row.get('diagnostics'), encode_ms=row['encode_ms'],
                  first_frame=row.get('first_frame'), session_ms=row.get('session_ms'),
                  decisions=row.get('decisions'), focus_review=row.get('focus_review'),
                  lab_control=row.get('lab_control'), lab_stop=row.get('lab_stop'), training=row.get('training'),
                  aim_drill=row.get('aim_drill'),
                  frame_indices=row.get('frame_indices'), captured_frames=row.get('captured_frames'),
                  focus_reviews=row.get('focus_reviews'), shot_records=row.get('shot_records'),
                  sample_stride=row.get('sample_stride'), capture_settings=row.get('capture_settings')))
            write(output/'model_versions'/(key+'.json'), row['model_versions'])
            continue
        if 'physics_examples' in row:
            write(output/'physics_examples'/(key+'.json'),dict(session=row['physics_session'],examples=row['physics_examples'],usable=False))
        if 'roll_predictions' in row:
            write(output/'roll_predictions'/(key+'.json'),dict(usable=False,roll_predictions=row['roll_predictions']))
        if 'forecast' in row:
            write(output/'predictions'/(key+'.json'), dict(forecast=row['forecast'], usable=False,
                  endpoint_errors=row.get('endpoint_errors'), pot_mismatch=row.get('pot_mismatch')))
        if 'stroke' in row:
            write(output/'strokes'/(key+'.json'), dict(stroke=row['stroke'], usable=False))
        write(output/'observations'/(key+'.json'), row['observations'])
        write(output/'model_versions'/(key+'.json'), row['model_versions'])
        write(output/'trajectories'/(key+'.json'), row['trajectories'])
        if 'training_reports' in row:
            write(output/'training_reports'/(key+'.json'), row['training_reports'])
        if row['source'] == 'observation' and 'actual_results' in row:
            write(output/'actual_results'/(key+'.json'), row['actual_results'])
        if row['source'] == 'simulator':
            for i, shot in enumerate(row['trajectories']):
                for name in ('predictions', 'actual_results'):
                    write(output/name/f'{key}-{i}.json', shot[name])
            for i, image in enumerate(row['screenshots']):
                png(output/'screenshots'/f'{key}-{i}.png', image)
        if row['failed_cases'] != 'none':
            write(output/'failed_cases'/(key+'.json'), dict(id=key, reason=row['failed_cases'],
                  errors=row.get('errors'), images=[f'screenshots/{key}-{i}.png' for i in range(len(row.get('screenshots', [])))]))
    sim = [r for r in rows.values() if r['source'] == 'simulator']
    candidate, comparison = fit(sim, validated_model(old), version)
    report = dict(game_id='pool', total_records=len(rows), simulator_experiments=len(sim), observed_tracks=sum(r['source'] == 'observation' for r in rows.values()),
                  screen_segments=sum(r['source'] == 'screen' for r in rows.values()),
                  screen_frames=screen_frames, unreadable_frames=missing_frames, frame_issues=dict(frame_issues),
                  measured_pulls=sum('stroke' in r for r in rows.values()),
                  screen_forecasts=sum('forecast' in r for r in rows.values()),
                  compared_forecasts=sum('endpoint_errors' in r for r in rows.values()),
                  usable=sum(eligible(r) for r in sim), failed_cases=[r['id'] for r in rows.values() if r['failed_cases'] != 'none' and r['source'] != 'screen'],
                  comparison=comparison)
    expected = sum(r['expected'] for r in sim)
    report['simulator_detection_accuracy'] = sum(r['hits'] for r in sim)/expected if expected else None
    report['real_detection_accuracy'] = None
    report['mean_absolute_errors'] = {}
    for key in ('angle_deg', 'power', 'rail_deg', 'final'):
        values = [r['errors'][key] for r in sim if key in r['errors']]
        report['mean_absolute_errors'][key] = statistics.mean(values) if values else None
    difficult = collections.Counter(r['stage'] for r in sim if r['failed_cases'] != 'none')
    report['recommendation'] = (f"ทบทวนขั้น {difficult.most_common(1)[0][0]} และกรณีผิดพลาด" if difficult else
                                "เพิ่มตัวอย่างโต๊ะจริงที่ตรวจคำตอบด้วยคน")
    write(output/'training_reports'/'summary.json', report)
    if comparison['passed']:
        write(output/'model_versions'/f'wp-{version}.json', candidate)
    return report


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('folder', type=Path, help='private directory with WP batches only')
    parser.add_argument('output', type=Path)
    parser.add_argument('--version', required=True)
    parser.add_argument('--previous', type=Path)
    parser.add_argument('--download', help='private wp-recordings-YYYY-MM release (legacy recordings-YYYY-MM supported)')
    parser.add_argument('--trace-sha', help='restrict the download to one known WP trace')
    args = parser.parse_args()
    if args.trace_sha and not args.download:
        parser.error('--trace-sha requires --download')
    os.umask(0o077)
    if args.download:
        download(args.download, args.folder, args.trace_sha)
    old = json.loads(args.previous.read_bytes()) if args.previous else BASELINE
    report = process(args.folder, args.output, old, args.version)
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
