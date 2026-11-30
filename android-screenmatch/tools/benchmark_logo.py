#!/usr/bin/env python3
"""Compare v0.6 full-screen retrieval and v0.7 logo retrieval with identical screenshots/OCR."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import statistics
import subprocess
import time

parser = argparse.ArgumentParser()
parser.add_argument('--adb', default='/home/kdj/.local/share/mobile-phish-lab/sdk/platform-tools/adb')
parser.add_argument('--serial', default='emulator-5580')
parser.add_argument('--before-apk', type=Path, required=True)
parser.add_argument('--after-apk', type=Path, required=True)
parser.add_argument('--test-apk', type=Path, required=True)
parser.add_argument('--output-dir', type=Path, required=True)
parser.add_argument('--iterations', type=int, default=20)
parser.add_argument('--fixtures', default='logo/naver_login_w390.png,logo/cj_service_guide_w390.png,logo/gov24_life_guide_w390.png,benchmark-screen.png')
args = parser.parse_args()
if not args.serial.startswith('emulator-'):
    raise SystemExit('This benchmark modifies test permissions and only supports emulators.')
out = args.output_dir
out.mkdir(parents=True, exist_ok=True)
package = 'kr.screenmatch.lab'

def adb(*parts, timeout=30):
    return subprocess.check_output([args.adb, '-s', args.serial, *map(str, parts)],
                                   timeout=timeout, stderr=subprocess.STDOUT)

def shell(*parts, **kw):
    return adb('shell', *parts, **kw).decode()

def stats(values):
    return dict(n=len(values), median=statistics.median(values), mean=statistics.mean(values),
                minimum=min(values), maximum=max(values))

original_ops = shell('appops', 'get', package, 'SYSTEM_ALERT_WINDOW')
match = re.search(r'SYSTEM_ALERT_WINDOW:\s*(\w+)', original_ops)
overlay_mode = match[1] if match else 'default'
original_package = shell('dumpsys', 'package', package)
notifications = bool(re.search(r'android.permission.POST_NOTIFICATIONS: granted=true', original_package))
(out / 'permissions-before.txt').write_text(original_ops + '\n' + original_package)
reports = []
metadata = {
    'serial': args.serial, 'order': ['before-a', 'after-a', 'after-b', 'before-b'],
    'measured_per_process': args.iterations, 'first_per_process': 1, 'warmup_per_process': len(args.fixtures.split(',')),
    'fixtures': args.fixtures.split(','),
    'scope': 'submit(bitmap) to finished callback; includes PNG save, search, OCR; excludes capture/decode/UI',
    'notifications_and_overlay': 'disabled identically for both APKs during benchmark',
    'fingerprint': shell('getprop', 'ro.build.fingerprint').strip(),
    'cpus': shell('getconf', '_NPROCESSORS_ONLN').strip(),
    'meminfo': shell('cat', '/proc/meminfo'),
    'apk_sha256': {kind: hashlib.sha256(path.read_bytes()).hexdigest() for kind, path in
                   [('before', args.before_apk), ('after', args.after_apk), ('test', args.test_apk)]},
}
(out / 'environment.json').write_text(json.dumps(metadata, indent=2))
try:
    adb('install', '-r', args.test_apk, timeout=90)
    for name in metadata['order']:
        apk = args.before_apk if name.startswith('before') else args.after_apk
        print(f'{name}: installing {apk.name}', flush=True)
        adb('install', '-r', '-d', apk, timeout=90)
        shell('appops', 'set', package, 'SYSTEM_ALERT_WINDOW', 'ignore')
        shell('pm', 'revoke', package, 'android.permission.POST_NOTIFICATIONS')
        shell('am', 'force-stop', package)
        shell('input', 'keyevent', 'KEYCODE_WAKEUP')
        time.sleep(5)
        print(f"{name}: first + {len(args.fixtures.split(','))} warmups + {args.iterations} measured scans", flush=True)
        log = shell('am', 'instrument', '-w', '-r', '-e', 'class',
                    'kr.screenmatch.lab.ScanBenchmarkTest', '-e', 'benchmark', 'true',
                    '-e', 'benchmarkRun', name, '-e', 'benchmarkIterations', args.iterations, '-e', 'benchmarkFixtures', args.fixtures,
                    'kr.screenmatch.lab.test/androidx.test.runner.AndroidJUnitRunner', timeout=600)
        (out / f'{name}.log').write_text(log)
        if 'OK (1 test)' not in log:
            raise RuntimeError(f'Benchmark failed; see {out / (name + ".log")}')
        raw = shell('run-as', package, 'cat', f'files/benchmark-{name}.json')
        (out / f'{name}.json').write_text(raw)
        report = json.loads(raw)
        reports.append(report)
        warm = [s for s in report['samples'] if s['phase'] == 'measured']
        print(f'{name}: median search {statistics.median(s["search_ms"] for s in warm):.1f} ms, '
              f'pipeline {statistics.median(s["pipeline_ms"] for s in warm):.1f} ms', flush=True)
    reference = reports[0]
    for report in reports[1:]:
        for fixture in metadata['fixtures']:
            for key in ['width','height','korean_text','latin_text','hosts']:
                assert reference['outputs'][fixture][key] == report['outputs'][fixture][key], f'{fixture} {key} changed'
    summary = {'ocr_input_parity': True, 'search_outputs_expected_to_differ': True,
               'timings_ms': {}, 'first_scans': {}, 'per_fixture': {}}
    for kind in ['before','after']:
        samples = [s for r in reports if r['run'].startswith(kind) for s in r['samples'] if s['phase']=='measured']
        summary['timings_ms'][kind] = {key:stats([s[key] for s in samples]) for key in ['search_ms','ocr_ms','pipeline_ms']}
        summary['first_scans'][kind] = [r['samples'][0] for r in reports if r['run'].startswith(kind)]
        for fixture in metadata['fixtures']:
            subset=[s for s in samples if s['fixture']==fixture]
            summary['per_fixture'].setdefault(fixture,{})[kind] = {
                key:stats([s[key] for s in subset]) for key in ['search_ms','ocr_ms','pipeline_ms']}
    # Same-version repetition must preserve rankings; cross-model rankings are not equivalent.
    for left,right in [(reports[0],reports[3]),(reports[1],reports[2])]:
        for fixture in metadata['fixtures']:
            a=left['outputs'][fixture]['ranking'];b=right['outputs'][fixture]['ranking']
            assert len(a)==len(b)
            for x,y in zip(a,b):assert x['id']==y['id'] and abs(x['similarity']-y['similarity'])<1e-6
    summary['median_improvement'] = {}
    for key in ['search_ms', 'ocr_ms', 'pipeline_ms']:
        before = summary['timings_ms']['before'][key]['median']
        after = summary['timings_ms']['after'][key]['median']
        summary['median_improvement'][key] = dict(saved_ms=before-after, reduction_percent=100*(1-after/before),
                                                speedup=before/after)
    (out / 'summary.json').write_text(json.dumps(summary, indent=2))
    print(json.dumps(summary, indent=2), flush=True)
finally:
    # Leave the new application installed, with the user's previous permission choices.
    adb('install', '-r', args.after_apk, timeout=90)
    shell('appops', 'set', package, 'SYSTEM_ALERT_WINDOW', overlay_mode)
    shell('pm', 'grant' if notifications else 'revoke', package, 'android.permission.POST_NOTIFICATIONS')
