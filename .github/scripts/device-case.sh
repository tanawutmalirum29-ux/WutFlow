#!/usr/bin/env bash
# Each case runs in a new shell, so failures and EXIT diagnostics are independent.
set -euo pipefail
name=$1
out="device-evidence/$name"
mkdir -p "$out"

save_evidence() {
  timeout 15 adb logcat -d -t 2500 > "$out/logcat.txt" || true
  timeout 15 adb exec-out screencap -p > "$out/last-screen.png" || true
  timeout 15 adb exec-out run-as com.wutflow.app tar -cf - -C files qa-device 2>/dev/null |
    tar -xf - -C "$out" --wildcards 'qa-device/*.png' 'qa-device/*.xml' 'qa-device/*.txt' 2>/dev/null || true
}
trap save_evidence EXIT

# Never let a previous process, plot database or permission grant determine the next result.
for package in com.wutflow.app com.wutflow.app.test; do
  timeout 15 adb shell pm clear "$package" | tr -d '\r' | grep -x Success
done
adb logcat -c
adb shell appops set com.wutflow.app SYSTEM_ALERT_WINDOW allow
# Private recordings no longer request legacy external-storage permissions.
# Exercise API 28 with no grants; notification permission exists on API 33+.
if [[ "$API" -ge 33 ]]; then
  adb shell pm grant com.wutflow.app android.permission.POST_NOTIFICATIONS
fi

if [[ "$name" == profileTransfer ]]; then
  test_class=com.wutflow.app.CaptureTransferStoreTest
elif [[ "$name" == poolRemoteStore ]]; then
  test_class=com.wutflow.app.pool.PoolRemoteStoreTest
elif [[ "$name" == poolShotReplayStore ]]; then
  test_class=com.wutflow.app.pool.PoolShotReplayStoreTest
elif [[ "$name" == wpCommandService ]]; then
  test_class=com.wutflow.app.pool.bridge.WpCommandServiceTest
else
  test_class="com.wutflow.app.PrototypeDeviceTest#$name"
fi
timeout 150 adb shell am instrument -w -r -e class "$test_class" com.wutflow.app.test/androidx.test.runner.AndroidJUnitRunner |
  tee "$out/instrumentation.txt"
if [[ "$name" == poolRemoteStore || "$name" == poolShotReplayStore || "$name" == wpCommandService ]]; then
  # Class-wide instrumentation can grow as regression cases are added.
  # Require a nonempty successful summary, agreement with the runner's
  # discovered count, and one successful result per discovered test.
  # Do not accept skipped/failed/incomplete runs as a green build.
  result="$out/instrumentation.txt"
  announced=$(tr -d '\r' < "$result" | sed -nE 's/^INSTRUMENTATION_STATUS: numtests=([0-9]+)$/\1/p' | sort -u)
  passed=$(tr -d '\r' < "$result" | sed -nE 's/^OK \(([0-9]+) tests?\)$/\1/p')
  successful=$(tr -d '\r' < "$result" | grep -xc 'INSTRUMENTATION_STATUS_CODE: 0' || true)
  [[ "$passed" =~ ^[1-9][0-9]*$ && "$announced" == "$passed" && "$successful" == "$passed" ]]
  tr -d '\r' < "$result" | grep -Fxq 'INSTRUMENTATION_CODE: -1'
  if grep -Eq '^(FAILURES!!!|INSTRUMENTATION_STATUS_CODE: -[1-9])' "$result"; then
    echo "::error::WP class instrumentation reported a failure or skipped test"
    exit 1
  fi
else
  grep -Fq 'OK (1 test)' "$out/instrumentation.txt"
fi

# Run the isolated WG diagnostic trace on Android once, using no external game.
if [[ "$name" == recordingWithGuides && "$API" -ge 35 ]]; then
  timeout 60 adb shell am instrument -w -r -e class 'com.wutflow.app.gardens.WgJournalDeviceTest#startupRejectionIsVisibleEvenWithoutAnyObservation' com.wutflow.app.test/androidx.test.runner.AndroidJUnitRunner |
    tee "$out/wg-startup-trace.txt"
  grep -Fq 'OK (1 test)' "$out/wg-startup-trace.txt"
  # API 35 native window capture fixture, isolated from the video test.
  timeout 90 adb shell am instrument -w -r -e class 'com.wutflow.app.CleanWindowDeviceTest#realWindowScreenshotExcludesOverlay' com.wutflow.app.test/androidx.test.runner.AndroidJUnitRunner |
    tee "$out/clean-window-overlay.txt"
  grep -Fq 'OK (1 test)' "$out/clean-window-overlay.txt"
fi

# Verify the saved plot before the next pm clear. The database stays on the runner.
if [[ "$name" == poolSwitchAndRecovery ]]; then
  adb shell am force-stop com.wutflow.app
  adb shell am start -W -n com.wutflow.app/.MainActivity
  adb shell dumpsys activity services com.wutflow.app > "$RUNNER_TEMP/wp-after-restart.txt"
  if grep -Eq 'ServiceRecord.*(ScreenCaptureService|FloatingOverlayService)' "$RUNNER_TEMP/wp-after-restart.txt"; then
    echo "::error::WP restarted automation on cold start"
    exit 1
  fi
  adb exec-out run-as com.wutflow.app cat databases/pool.db > "$RUNNER_TEMP/pool.db"
  python3 - <<'PYWP'
import json, os, sqlite3
db = sqlite3.connect(os.path.join(os.environ['RUNNER_TEMP'], 'pool.db'))
state = json.loads(db.execute("SELECT value FROM state WHERE name='progress'").fetchone()[0])
assert state['total'] >= 2
assert db.execute('SELECT COUNT(*) FROM records').fetchone()[0] == state['total']
assert db.execute('SELECT COUNT(*) FROM outbox').fetchone()[0] == 0
print('WP records and model checkpoint retained after process death')
PYWP
  exit 0
fi
[[ "$name" == generalProfiles ]] || exit 0
adb shell am force-stop com.wutflow.app
test -z "$(adb shell pidof com.wutflow.app | tr -d '\r' || true)"
adb shell am start -W -n com.wutflow.app/.MainActivity
adb shell pidof com.wutflow.app
adb shell dumpsys activity services com.wutflow.app > "$RUNNER_TEMP/after-restart.txt"
if grep -Eq 'ServiceRecord.*(ScreenCaptureService|FloatingOverlayService)' "$RUNNER_TEMP/after-restart.txt"; then
  echo "::error::Capture or overlay started without user input"
  exit 1
fi
adb exec-out run-as com.wutflow.app cat databases/planting.db > "$RUNNER_TEMP/planting.db"
python3 - <<'PY'
import json, os, sqlite3
with sqlite3.connect(os.path.join(os.environ["RUNNER_TEMP"], "planting.db")) as db:
    plans = [json.loads(row[0]) for row in db.execute("SELECT payload FROM plans")]
by_slot = {plan["slot"]: plan for plan in plans}
assert len(plans) == len(by_slot) and set(by_slot) == {"field-01", "field-07", "field-08"}
saved = by_slot["field-01"]
assert saved["enabled"] is True and saved["priority"] == 2
assert saved["rotation"] == {"crops": ["CORN"], "repeat": True}
for slot in ("field-07", "field-08"):
    assert by_slot[slot]["enabled"] is False
    assert by_slot[slot]["priority"] == 1
    assert by_slot[slot]["rotation"] == {"crops": [], "repeat": True}
assert all(set(plan) == {"slot", "geometry", "enabled", "priority", "rotation"} for plan in plans)
print("Saved plot retained and automation stayed off after cold start")
PY
