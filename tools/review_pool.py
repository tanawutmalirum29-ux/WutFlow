"""Replay private WP screen clips offline, with no model updates or uploads."""
import argparse
from bisect import bisect_left
from collections import Counter
import hashlib
import json
import math
from pathlib import Path
import statistics
import subprocess
import tempfile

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
    match_pts(record, pts)
    if record.get('video_clock') == 'surface_elapsed':
        # Recorder frames and AI samples are separate clocks on a single
        # alternating VirtualDisplay. Replay actual MP4 pixels/timestamps.
        record['_video_pts']=[t-pts[0] for t in pts]
    return record


def match_pts(record, pts):
    times = [ms for ms, _ in record['frames']]
    if record.get('video_clock')=='surface_elapsed':
        if not pts or any(b<=a for a,b in zip(pts,pts[1:])) or (times and times[-1]>pts[-1]-pts[0]+1000):
            raise ValueError('invalid surface recording timing')
        return
    count = record.get('captured_frames', len(times))
    # PoolScreenClip appends an encoder hold for a single captured frame.
    if count == 1 and pts == [0, 100]:
        pts = pts[:1]
    indices = record.get('frame_indices', list(range(len(times))))
    if len(pts) != count or len(indices) != len(times) or any(
            n < 0 or n >= len(pts) or abs(pts[n]-t) > 1 for n,t in zip(indices,times)):
        raise ValueError('MP4 timestamps do not match JSON')


def aim_summary(record):
    """Use the complete counters. The retained event tail can start midway through a hold."""
    log = record.get('lab_control') or {}
    if not log.get('aim'):
        return None

    def metrics(values):
        n = values['locks']
        return dict(values, mean_drags=values['locked_drags']/n if n else None,
                    mean_lock_ms=values['lock_ms']/n if n else None,
                    one_drag_rate=values['one_drag']/n if n else None)

    totals = log['aim']
    result = metrics(totals)
    for k in ('first', 'recent'):
        result[k] = metrics(totals[k])
    result['unlocked_drags'] = totals['drags']-totals['locked_drags']
    result['omitted_events'] = log['omitted']
    result['segments'] = [x for x in log['events'] if x['kind']=='ROTATE']
    return result


def training_summary(record):
    """Link verified TRAIN examples to nearby video frames for human review only."""
    train = record.get('training')
    if train is None:
        return None
    if (train['session_id'] != record['session_id'] or train['game_id'] != 'pool'
            or train['role'] != 'TRAIN' or record['video_clock'] != 'surface_elapsed'):
        raise ValueError('training session mismatch')
    pts = record['_video_pts']
    summary = {k: train[k] for k in ('game_id', 'session_id', 'shots', 'usable', 'winner', 'generation',
                                      'checkpoint_sha256', 'history', 'controllers', 'omitted_history', 'omitted_examples')}
    settings = record.get('capture_settings', {})
    if 'locked_pct' in settings:
        summary['locked_pct'] = settings['locked_pct']
    if settings.get('training_drill') == 'SOLO':
        summary['drill'] = 'SOLO'
        summary['trigger'] = 'W' if settings.get('manual_solo') else 'AUTO'
        # Only the retained details have a per-shot reason. Do not
        # extrapolate those counts across the omitted part of a long clip.
        rows = [dict(shot['solo_result'], end_ms=shot['t_ms'])
                for shot in record.get('shot_records', []) if 'solo_result' in shot]
        if rows:
            summary['solo_results'] = rows
            summary['retained_basis'] = dict(Counter(r['basis'] for r in rows))
            summary['retained_skips'] = dict(Counter(r['reason'] for r in rows if r['basis'] == 'SKIP'))
    summary['examples'] = []
    for example in train['examples']:
        # A nearby frame is a navigation aid. Do not attribute the logged
        # command to a frame across a recording gap or invent a frame number.
        t = example['t_ms']
        i = bisect_left(pts, t)
        candidates = pts[max(i-1, 0):i+1]
        nearest = min(candidates, key=lambda p: abs(p-t)) if candidates else None
        if nearest is not None and abs(nearest-t) > 500:
            nearest = None
        summary['examples'].append(dict(example, nearest_video_ms=nearest))
    return summary


def replay(paths, records, classpath, continuous=False):
    with tempfile.TemporaryDirectory() as temp:
        inputs=[]
        for p,record in zip(paths,records):
            source=p.with_suffix('.json')
            if '_video_pts' not in record:
                inputs.append(source)
                continue
            # The original JSON remains hash-verified and unchanged. This
            # temporary replay input carries real video timestamps only.
            trace=json.loads(source.read_text())
            trace['events'][0]['data']['frames']=[[t,None] for t in record['_video_pts']]
            target=Path(temp)/source.name
            target.write_text(json.dumps(trace))
            inputs.append(target)
        command=['java', *(['-Dwp.replay.session=true'] if continuous else []),'-cp',classpath,
                 'com.wutflow.app.pool.PoolReplayReviewKt',*(str(p) for p in inputs)]
        with subprocess.Popen(command,stdin=subprocess.PIPE,stdout=subprocess.PIPE) as runner:
            for p,record in zip(paths,records):
                pts=record.get('_video_pts')
                times=pts if pts is not None else [f[0] for f in record['frames']]
                indices=record.get('frame_indices') if pts is None else None
                select_filter=[]
                if indices is not None and len(indices)!=record['captured_frames']:
                    select_filter=['-vf','select='+'+'.join(f'eq(n\\,{i})' for i in indices)]
                subprocess.run(['ffmpeg','-nostdin','-v','error','-xerror','-protocol_whitelist','file,pipe',
                                '-i',p.with_suffix('.mp4'),'-map','0:v:0',*select_filter,'-fps_mode','passthrough','-enc_time_base','1:1000',
                                '-frames:v',str(len(times)),'-pix_fmt','bgra','-f','rawvideo','-'],
                               stdout=runner.stdin,check=True)
                result=json.loads(runner.stdout.readline())
                if result['id']!=p.stem or [r[0] for r in result['rows']]!=times:
                    raise ValueError('incorrect replay order')
                yield result
            runner.stdin.close()
            if runner.wait():raise RuntimeError('JVM failed')


def route_errors(rows, labels, radius=7):
    """Manual [target_x, target_y, later_x, later_y] in original pixels.
    Only use the first unobstructed leg. No points from the output overlay.
    """
    missing = set(labels)
    counts = Counter()
    deviations = []
    for row in rows:
        ms = str(row[0])
        if ms not in missing:
            continue
        missing.remove(ms)
        x, y, u, v = labels[ms]
        if not all(math.isfinite(n) for n in (x, y, u, v)) or math.hypot(u-x, v-y) < 4 * radius:
            raise ValueError('short or invalid object displacement')
        counts['labelled'] += 1
        if len(row) < 8 or not row[7] or not row[1]:
            counts['abstained'] += 1
            continue
        l, t, r, b = row[1]['table']
        points = [(l+a*(r-l), t+c*(b-t)) for a, c in row[7]['path']]
        px, py = points[0]
        if math.hypot(x-px, y-py) > radius:
            counts['wrong_target'] += 1
            continue
        end = next(((a, c) for a, c in points[1:] if math.hypot(a-px, c-py) > 2), None)
        if not end:
            counts['abstained'] += 1
            continue
        expected = math.atan2(v-y, u-x)
        predicted = math.atan2(end[1]-py, end[0]-px)
        deviations.append(abs(math.degrees(math.remainder(predicted-expected, math.tau))))
    if missing:
        raise ValueError('route labels without a matching timestamp')
    return dict(counts, compared=len(deviations), angle_error_deg=deviations,
                mean_angle_deg=statistics.mean(deviations) if deviations else None)


def preview_stability(rows, holds):
    """Compare consecutive visible previews inside manually reviewed still-aim windows.

    Input rows use screen pixels for the table rectangle. Physical tracks, not
    list indices or ball numbers, identify endpoints. Never bridge missing frames.
    """
    result = []
    previous_end = -1
    rows = list(rows)
    for start, end in holds:
        if not previous_end < start < end:
            raise ValueError('expected ordered, non-overlapping hold intervals in ms')
        previous_end = end
        previous = None
        frames = visible = changed = 0
        shifts = []
        for row in rows:
            ms, detection = row[:2]
            if not start <= ms <= end:
                continue
            frames += 1
            board = row[10] if len(row) > 10 else None
            if not detection or not board or board['moving'] or not board.get('preview_pct') or board['contact_only']:
                previous = None
                continue
            left, top, right, bottom = detection['table']
            tracks = row[8]
            points = {}
            for line in board['lines']:
                x, y = line['points'][-1]
                points[tracks[line['index']]] = (left+x*(right-left), top+y*(bottom-top))
            if not points or len(points) != len(board['lines']):
                raise ValueError('missing or ambiguous preview tracks')
            visible += 1
            if previous is not None:
                at, pct, prior = previous
                if pct == board['preview_pct'] and 0 < ms-at <= 350:
                    changed += prior.keys() != points.keys()
                    common = prior.keys() & points.keys()
                    if common:
                        shifts.append(max(math.dist(prior[k], points[k]) for k in common))
            previous = ms, board['preview_pct'], points
        if not frames:
            raise ValueError('hold interval outside replay')
        result.append(dict(start_ms=start, end_ms=end, frames=frames, visible=visible,
                           compared=len(shifts), jumps_5px=sum(s >= 5 for s in shifts),
                           max_shift_px=max(shifts, default=None), line_set_changes=changed))
    return result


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
        if 0 in ids:
            counts['cue_visible'] += 1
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
        counts['cue_correct'] += int(0 in correct)
        counts['cue_detected'] += sum(n == 0 for n, _, _ in found)
        counts['complete'] += int(bool(truth) and len(used) == len(truth) == len(found)
                                  and len(correct) == len(truth))
        counts['negative_frames'] += int(not truth)
        counts['negative_false_positive'] += int(not truth and bool(found))
        counts['matched'] += len(used)
        counts['correct_ids'] += len(correct)
        counts['links'] += len(previous & ids)
        counts['correct_links'] += len(recognized & correct)
        previous, recognized = ids, correct
    if missing:
        raise ValueError('labels without a matching timestamp')
    def ratio(n, d):
        return n / d if d else None

    return dict(counts, precision=ratio(counts['matched'], counts['detected']),
                recall=ratio(counts['matched'], counts['visible']),
                f1=ratio(2 * counts['matched'], counts['detected'] + counts['visible']),
                cue_recall=ratio(counts['cue_correct'], counts['cue_visible']),
                id_accuracy=ratio(counts['correct_ids'], counts['labelled_ids']),
                center_sum_px=sum(distances),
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
    groups = {'train', 'validation', 'test'} if 'train' in split else {'development', 'test'}
    if set(split) != groups or group not in groups or any(not isinstance(v, list) for v in split.values()):
        raise ValueError('use development/test or train/validation/test')
    ids = [key for keys in split.values() for key in keys]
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
    parser.add_argument('--split', choices=('development', 'train', 'validation', 'test'), required=True)
    parser.add_argument('--session', action='store_true', help='require consecutive parts in one split and preserve track history')
    args = parser.parse_args()
    paths = select(args.folder, args.split)
    records = [load(p) for p in paths]
    args.output.mkdir(mode=0o700, exist_ok=False)
    for i, result in enumerate(replay(paths, records, args.classpath, args.session)):
        p, rec = paths[i], records[i]
        aim = aim_summary(rec)
        if aim is not None:
            result['aim'] = aim
        if 'wp_events' in rec:
            result['wp_events'] = rec['wp_events']
        if 'aim_drill' in rec:
            result['aim_drill'] = rec['aim_drill']
        if 'training' in rec:
            result['training'] = training_summary(rec)
        rows = result['rows']
        result['counts'] = Counter(row[2] for row in rows)
        result['mean_ms'] = statistics.mean(row[3] for row in rows)/1e6
        if rows and len(rows[0]) >= 6:
            stages = ('table', 'pockets', 'segmentation', 'balls', 'controls', 'tracking')
            result['stage_ms'] = {}
            for k, stage in enumerate(stages):
                values = sorted(row[5][k]/1e6 for row in rows if row[5][k] is not None)
                if values:
                    result['stage_ms'][stage] = dict(n=len(values), p50=statistics.median(values),
                                                     p95=values[math.ceil(.95*len(values))-1])
        directions = p.with_suffix('.routes')
        if directions.exists():
            result['routes'] = route_errors(pixels(rows, rec['resolution']), json.loads(directions.read_text()))
        holds = p.with_suffix('.holds')
        if holds.exists():
            result['preview_stability'] = preview_stability(pixels(rows, rec['resolution']), json.loads(holds.read_text()))
        labels = p.with_suffix('.labels')
        if labels.exists():
            result['metrics'] = score(pixels(rows, rec['resolution']), json.loads(labels.read_text()))
        (args.output/(p.stem+'.json')).write_text(json.dumps(result))


if __name__ == '__main__':
    main()
