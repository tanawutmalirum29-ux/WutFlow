"""Fit a conservative WP colour fallback from private, human-reviewed labels.
No uploads or activation. Labels use pixel edge coordinates as in review_pool.
One measured table height per run. Do not mix scales or split a stationary shot.
"""
import argparse
import json
import math
from pathlib import Path
import statistics
import subprocess

from review_pool import load, select


def features(rgb, w, h, x, y, radius):
    colors = []
    edge = total = 0
    x, y = int(x-.5), int(y-.5)
    r = int(radius)
    if not (r <= x < w-r and r <= y < h-r):
        raise ValueError('incomplete disk')
    for dy in range(-r, r+1):
        for dx in range(-r, r+1):
            d = dx*dx + dy*dy
            if d > radius*radius*.89:
                continue
            total += 1
            k = 3*((y+dy)*w+x+dx)
            c = rgb[k:k+3]
            high, low = max(c), min(c)
            if low > 166 and high-low < 64:
                edge += d > radius*radius*.46
            elif high >= 66 and high-low > 45:
                colors.append(c)
    if len(colors) < .14*total:
        raise ValueError('insufficient colour evidence')
    return edge/total, tuple(round(statistics.mean(v)) for v in zip(*colors))


def train(folder, height):
    if not 190 <= height <= 4096:
        raise ValueError('requires measured glossy table height')
    families = [[] for _ in range(7)]
    rims = [[], []]
    for path in select(folder, 'train'):
        record = load(path)
        w, h = record['resolution']
        if height > h:
            raise ValueError('invalid height')
        labels = json.loads(path.with_suffix('.labels').read_text())
        times = [str(t) for t, _ in record['frames']]
        for ms, truth in labels.items():
            if not truth:
                continue
            # Decode only the requested frame. Never read predictions as labels.
            rgb = subprocess.check_output([
                'ffmpeg', '-v', 'error', '-xerror', '-nostdin', '-protocol_whitelist', 'file,pipe',
                '-i', path.with_suffix('.mp4'), '-vf', f'select=eq(n\\,{times.index(ms)})',
                '-frames:v', '1', '-pix_fmt', 'rgb24', '-f', 'rawvideo', '-'])
            if len(rgb) != w*h*3:
                raise ValueError('incomplete image')
            seen = set()
            for number, x, y in truth:
                if number is None:
                    continue
                if type(number) is not int or not 0 <= number < 16 or number in seen:
                    raise ValueError('invalid or duplicate number')
                seen.add(number)
                if number in (0, 8):
                    continue
                edge, color = features(rgb, w, h, x, y, height*.0295)
                families[number % 8 - 1].append(color)
                rims[number > 8].append(edge)
    if not all(families) or not all(rims) or max(rims[0]) >= min(rims[1]):
        raise ValueError('missing families or overlapping rim evidence, hold for review')
    return dict(centres=[[round(statistics.median(v)) for v in zip(*rows)] for rows in families],
                max_solid_edge=math.ceil(max(rims[0])*1000)/1000,
                min_stripe_edge=min(rims[1]), counts=list(map(len, families)))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    parser.add_argument('--height', type=int, required=True)
    args = parser.parse_args()
    print(json.dumps(train(args.folder, args.height)))
