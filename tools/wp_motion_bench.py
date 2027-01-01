"""Run WP reader A/B on Linux after :app:compileDebugUnitTestKotlin.
Supply a separate directory of classes built from the comparison commit.
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import time


ROOT = Path(__file__).resolve().parents[1]


def java_paths(old):
    builds = ROOT / 'app/build/intermediates/built_in_kotlinc'
    current = builds / 'debug/compileDebugKotlin/classes'
    tests = builds / 'debugUnitTest/compileDebugUnitTestKotlin/classes'
    lib = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')) / 'caches/modules-2/files-2.1'
    jars = [next((lib / path).glob('*/*.jar')) for path in
            ('org.json/json/20250517', 'org.jetbrains.kotlin/kotlin-stdlib/2.4.21')]
    pkg = Path('com/wutflow/app/pool')
    for folder, binary in ((old, 'PoolVision'), (current, 'MotionScanner'),
                           (tests, 'MotionReplay')):
        if not (folder / pkg / (binary+'.class')).is_file():
            raise ValueError(f'missing {binary} in {folder}')
    if old.resolve() == current.resolve() or (old / pkg / 'MotionScanner.class').exists():
        raise ValueError('expected a pre-tracking comparison build')
    return [tests, current, *jars]


def compare(args):
    base = java_paths(args.old_classes)
    if args.cpu is not None:
        os.sched_setaffinity(0, {args.cpu})
    for mode in ('full', 'local'):
        paths = [args.old_classes, *base] if mode == 'full' else base
        command = ['java', '-XX:ActiveProcessorCount=1', '-XX:+UseSerialGC', '-Xms96m', '-Xmx384m',
                   '-cp', os.pathsep.join(map(str, paths)), 'com.wutflow.app.pool.MotionReplay',
                   str(args.directory), mode]
        start = time.monotonic()
        with subprocess.Popen(command) as process:
            _, status, usage = os.wait4(process.pid, 0)
            process.returncode = os.waitstatus_to_exitcode(status)
            if process.returncode:
                raise subprocess.CalledProcessError(process.returncode, command)
        print(json.dumps(dict(mode=mode, elapsed_s=time.monotonic()-start,
                              user_s=usage.ru_utime, system_s=usage.ru_stime,
                              rss_kib=usage.ru_maxrss)), flush=True)
    subprocess.run([sys.executable, str(Path(__file__).with_name('wp_motion_metrics.py')),
                    str(args.directory)], check=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('old_classes', type=Path)
    parser.add_argument('--cpu', type=int)
    compare(parser.parse_args())
