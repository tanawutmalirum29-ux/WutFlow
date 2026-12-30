"""Replay private WP screen clips offline, with no model updates or uploads."""
import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path
import statistics
import subprocess

from train_pool import verify


def load(receipt):
    meta = json.loads(receipt.read_text())
    movie, side = receipt.with_suffix('.mp4'), receipt.with_suffix('.json')
    with movie.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
    if meta['id'] != receipt.stem or digest != meta['sha256']:
        raise ValueError('clip identity or hash mismatch')
    trace = side.read_bytes()
    record, = verify(trace, meta['trace_sha256'])['records']
    if record['source'] != 'screen' or 'settings' not in json.loads(trace):
        raise ValueError('requires an original pool_screen trace')
    probe = subprocess.check_output(['ffprobe', '-v', 'error', '-protocol_whitelist', 'file,pipe',
                                     '-select_streams', 'v:0', '-show_entries',
                                     'stream=width,height:frame=best_effort_timestamp_time', '-of', 'json', movie])
    info = json.loads(probe)
    stream, = info['streams']
    if [stream['width'], stream['height']] != record['resolution']:
        raise ValueError('resolution mismatch')
    pts = [round(float(frame['best_effort_timestamp_time'])*1000) for frame in info['frames']]
    times = [ms for ms, _ in record['frames']]
    # PoolScreenClip appends an encoder hold for a single captured frame.
    if len(times) == 1 and pts == [0, 100]:
        pts.pop()
    if len(times) != len(pts) or any(abs(a-b) > 1 for a, b in zip(pts, times)):
        raise ValueError('MP4 timestamps do not match JSON')
    return record


def replay(paths, records, classpath):
    command = ['java', '-cp', classpath, 'com.wutflow.app.pool.PoolReplayReviewKt',
               *(str(p.with_suffix('.json')) for p in paths)]
    with subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as runner:
        for p, record in zip(paths, records):
            subprocess.run(['ffmpeg', '-nostdin', '-v', 'error', '-xerror', '-protocol_whitelist', 'file,pipe',
                            '-i', p.with_suffix('.mp4'), '-map', '0:v:0', '-fps_mode', 'passthrough', '-enc_time_base', '1:1000',
                            '-frames:v', str(len(record['frames'])), '-pix_fmt', 'bgra', '-f', 'rawvideo', '-'],
                           stdout=runner.stdin, check=True)
            result = json.loads(runner.stdout.readline())
            if result['id'] != p.stem or [r[0] for r in result['rows']] != [f[0] for f in record['frames']]:
                raise ValueError('incorrect replay order')
            yield result
        runner.stdin.close()
        if runner.wait():
            raise RuntimeError('JVM failed')


def score(rows, labels, radius=7):
    """Labels keyed by ms. Each frame is exhaustive, in original pixels.
    A labelled number is optional. Only consecutive labels can form a link.
    """
    counts = Counter()
    distances = []
    previous, recognized = set(), set()
    missing = set(labels)
    for ms, detection, *_ in rows:
        truth = labels.get(str(ms))
        if truth is None:
            previous, recognized = set(), set()
            continue
        missing.remove(str(ms))
        ids = {n for n, _, _ in truth if n is not None}
        if len(ids) != sum(n is not None for n, _, _ in truth):
            raise ValueError('duplicate label')
        counts['labelled_frames'] += 1
        counts['visible'] += len(truth)
        counts['labelled_ids'] += len(ids)
        found = []
        if detection:
            l, t, r, b = detection['table']
            found = [(n, l+x*(r-l), t+y*(b-t)) for n, x, y, *_ in detection['balls']]
        counts['detected'] += len(found)
        counts['count_error'] += abs(len(found)-len(truth))
        pairs = sorted((math.hypot(x-u, y-v), i, j)
                       for i, (_, x, y) in enumerate(truth) for j, (_, u, v) in enumerate(found))
        used, taken, correct = set(), set(), set()
        for distance, i, j in pairs:
            if distance > radius or i in used or j in taken:
                continue
            used.add(i)
            taken.add(j)
            distances.append(distance)
            n = truth[i][0]
            if n is not None and n == found[j][0]:
                correct.add(n)
            elif n is not None and found[j][0] >= 0:
                counts['wrong_ids'] += 1
        counts['matched'] += len(used)
        counts['correct_ids'] += len(correct)
        counts['links'] += len(previous & ids)
        counts['correct_links'] += len(recognized & correct)
        previous, recognized = ids, correct
    if missing:
        raise ValueError('labels without a matching timestamp')
    return dict(counts, center_sum_px=sum(distances),
                center_mean_px=statistics.mean(distances) if distances else None)


def pixels(rows, size):
    w, h = size
    for ms, detection, *rest in rows:
        if detection:
            l, t, r, b = detection['table']
            detection = dict(detection, table=[l*w, t*h, r*w, b*h])
        yield ms, detection, *rest


def select(folder, group):
    split = json.loads((folder/'split.json').read_text())
    ids = split['development'] + split['test']
    if len(ids) != len(set(ids)) or not all(len(k) == 32 and set(k) <= set('0123456789abcdef') for k in ids):
        raise ValueError('clip overlap or malformed ID')
    # A re-upload may have a new ID. Compare receipts across both groups
    # before decoding any selected clip, without opening the other videos.
    seen = set()
    for key in ids:
        meta = json.loads((folder/(key+'.receipt')).read_text())
        if meta['id'] != key or meta['sha256'] in seen:
            raise ValueError('receipt mismatch or repeated video')
        seen.add(meta['sha256'])
    if not split[group]:
        raise ValueError('empty input')
    return [folder/(key+'.receipt') for key in split[group]]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--classpath', required=True)
    parser.add_argument('--split', choices=('development', 'test'), required=True)
    args = parser.parse_args()
    paths = select(args.folder, args.split)
    records = [load(p) for p in paths]
    args.output.mkdir(mode=0o700, exist_ok=False)
    for i, result in enumerate(replay(paths, records, args.classpath)):
        p, rec = paths[i], records[i]
        rows = result['rows']
        result['counts'] = Counter(row[2] for row in rows)
        result['mean_ms'] = statistics.mean(row[3] for row in rows)/1e6
        labels = p.with_suffix('.labels')
        if labels.exists():
            result['metrics'] = score(pixels(rows, rec['resolution']), json.loads(labels.read_text()))
        (args.output/(p.stem+'.json')).write_text(json.dumps(result))


if __name__ == '__main__':
    main()
