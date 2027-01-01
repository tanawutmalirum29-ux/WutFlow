"""Export the private results of GridReplayTest as local HTML and numerical CSV."""
import argparse
from bisect import bisect_right
from math import dist
import csv
import json
from pathlib import Path
from statistics import mean


def predicted_at(trace, ms):
    # Trace samples are UV, the report uses H and the original observation times.
    samples = trace['path']
    j = bisect_right(samples, ms, key=lambda p: p[0])
    t, _, u, v, *_ = samples[j-1]
    if j < len(samples):
        q, _, x, y, *_ = samples[j]
        u += (x-u)*(ms-t)/(q-t)
        v += (y-v)*(ms-t)/(q-t)
    return round(2*u, 5), round(v, 5)


def export(folder, out):
    results = json.loads((folder/'results.json').read_text())
    survey = json.loads((folder/'fit.json').read_text())['survey']
    out.mkdir(mode=0o700, parents=True, exist_ok=True)
    groups = {}
    for role in ['train', 'test']:
        valid = [s for s in results[role] if not s['exclude']]
        groups[role] = dict(n=len(valid), total=len(results[role]))
        for key in ['before', 'after']:
            def average(values):
                samples = [x for x in values if x is not None]
                return [round(mean(samples), 5) if samples else None, len(samples)]
            groups[role][key] = dict(
                path=average(s[key]['mae_h'] for s in valid),
                stop=average(s[key]['stop_h'] for s in valid),
                angle=average(x for s in valid for x in s[key]['bank_deg']),
                post=average(x for s in valid for x in s[key]['post_bank_h']),
                missed=sum(s[key]['miss'] for s in valid))
    with (out/'WP-shots.csv').open('w', encoding='utf-8-sig', newline='') as file:
        writer = csv.writer(file)
        writer.writerow('split number exclusion t0_ms command_pct meter_pct aim_deg heading_deg x0_h y0_h speed_h_s '
                        'interval_ms travel_h x1_h y1_h duration_ms gap_ms mae_before_h mae_after_h stop_before_h '
                        'stop_after_h missed_before missed_after banks_json'.split())
        for role in groups:
            for r in results[role]:
                common = [role, r['index'], '|'.join(r['exclude']), r.get('t0'), r['command'], r['measured'], r['aim']]
                if r['exclude']:
                    writer.writerow(common)
                    continue
                m = r['observed']
                p = m['path_h']
                writer.writerow(common + [m['heading_deg'], *p[0][1:], m['speed_h_s'], m['interval_ms'], m['travel_h'],
                                          *p[-1][1:], p[-1][0], r['gap_ms']] +
                                [r[k][v] for v in ('mae_h', 'stop_h', 'miss') for k in ('before', 'after')] +
                                [json.dumps(m['banks'], separators=(',', ':'))])
    with (out/'WP-paths.csv').open('w', encoding='utf-8-sig', newline='') as file:
        writer = csv.writer(file)
        writer.writerow('split number pts_ms elapsed_ms observed_x_h observed_y_h interval_ms interval_speed_h_s '
                        'before_x_h before_y_h before_error_h after_x_h after_y_h after_error_h'.split())
        for role in groups:
            for r in results[role]:
                if r['exclude']:
                    continue
                last = None
                for i, sample in enumerate(r['observed']['path_h']):
                    ms, x, y = sample
                    dt = ms-last[0] if last else 0
                    velocity = round(dist(last[1:], (x, y))*1000/dt, 5) if dt else None
                    row = [role, r['index'], r['t0']+ms, ms, x, y, dt, velocity]
                    for k in ['before', 'after']:
                        row.extend(predicted_at(r[k]['trace'], ms))
                        row.append(r[k]['errors_h'][i])
                    writer.writerow(row)
                    last = sample
    template = Path(__file__).with_name('wp_grid_report.html').read_text()
    data = json.dumps(dict(results=results, summary=groups, survey=survey), allow_nan=False, separators=(',', ':'))
    (out/'WP-replay.html').write_text(template.replace('/*METRICS*/null', data.replace('<', r'\u003c')))
    print(json.dumps(groups, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    parser.add_argument('out', type=Path)
    args = parser.parse_args()
    export(args.folder, args.out)
