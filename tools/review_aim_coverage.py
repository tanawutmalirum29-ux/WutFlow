#!/usr/bin/env python3
"""Summarize actual WP rotation attempts by signed angle, not intended setup.
Input is the verified session JSON from Cloudflare; missing tail events are
reported as unknown rather than reconstructed or assumed zero.
"""
import argparse, json, math, statistics

def band(delta):
    magnitude=abs(delta)
    return ('CW' if delta>=0 else 'CCW')+'/'+next(label for limit,label in
        [(40,'0-40'),(80,'40-80'),(120,'80-120'),(160,'120-160'),(181,'160-180')] if magnitude<limit)

def summarize(data):
    drill=data['aim_drill'];log=data['lab_control']
    groups={}
    for a in drill['attempts']:
        if 'goal_deg' not in a or a['status']=='CANCELLED':continue
        delta=math.remainder(a['goal_deg']-a['before_deg'],360)
        if abs(delta)<=.2:continue
        key=band(delta)
        events=[e for e in log['events'] if e.get('shot')==a['round'] and not e.get('reset') and e.get('kind')=='ROTATE' and e.get('delivered') is True]
        # An omitted head can break the reported arc. Only lengths with
        # all accepted segments in the saved tail are comparable.
        distance=None
        if len(events)==a['parts'] and all(len(e.get('path_px',[]))>=2 for e in events):
            distance=sum(math.dist(p,q) for e in events for p,q in zip(e['path_px'],e['path_px'][1:]))
        groups.setdefault(key,[]).append((a,distance))
    answer={}
    for key,rows in sorted(groups.items()):
        errors=[a['error_deg'] for a,_ in rows if 'error_deg' in a]
        distances=[d for _,d in rows if d is not None]
        answer[key]={'attempts':len(rows),'locked':len(errors),'failed':sum(a['status']=='FAILED' for a,_ in rows),
                     'mean_ms':round(statistics.mean(a['elapsed_ms'] for a,_ in rows),1),
                     'mean_drags':round(statistics.mean(a['drags'] for a,_ in rows),2),
                     'mean_error_deg':round(statistics.mean(errors),4) if errors else None,
                     'mean_path_px':round(statistics.mean(distances),1) if distances else None,
                     'path_samples':len(distances)}
    return {'app_version':data['app_version'],'stage':drill['stage'],'rounds':drill['rounds'],
            'retained_attempts':len(drill['attempts']),'omitted_attempts':drill['omitted'],'angle_bands':answer}

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('trace');args=p.parse_args()
    with open(args.trace) as f:doc=json.load(f)
    data=doc['events'][0]['data']
    print(json.dumps(summarize(data),ensure_ascii=False,indent=2))
