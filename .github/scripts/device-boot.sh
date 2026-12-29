#!/usr/bin/env bash
set -euo pipefail
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
sdkmanager emulator "system-images;android-${API};google_apis;x86_64"
echo "KERNEL==\"kvm\", OWNER=\"$(id -un)\", MODE=\"0600\"" | sudo tee /etc/udev/rules.d/99-wutflow-kvm.rules
sudo udevadm control --reload-rules
sudo udevadm trigger --name-match=kvm
sudo udevadm settle
export ANDROID_AVD_HOME
ANDROID_AVD_HOME=$(mktemp -d "$RUNNER_TEMP/wutflow-avd.XXXXXXXX")
adb start-server
echo no | avdmanager create avd -f -n wutflow -k "system-images;android-${API};google_apis;x86_64" --device pixel_2
config="$ANDROID_AVD_HOME/wutflow.avd/config.ini"
sed -i '/^disk.dataPartition.size[[:space:]]*=/d; /^vm.heapSize[[:space:]]*=/d' "$config"
memory=4096
heap=512
if [[ "${DEVICE_SUITE:-}" == pool ]]; then
  memory=1536
  heap=192
fi
echo "vm.heapSize=$heap" >> "$config"
echo 'disk.dataPartition.size=6144M' >> "$config"
emulator -accel-check
mkdir -p device-evidence
log=device-evidence/emulator.log
nohup emulator -avd wutflow -accel on -port 5554 -cores 2 -memory "$memory" -no-window -gpu swiftshader_indirect -feature -Vulkan -no-snapshot -no-audio -no-boot-anim -no-metrics -camera-back none > "$log" 2>&1 &
pid=$!
deadline=$((SECONDS+300))
ready=0
previous=
while ((ready < 4)); do
  if ((SECONDS >= deadline)) || ! kill -0 "$pid" 2>/dev/null; then
    echo "::error::Android emulator failed to boot"; tail -100 "$log"; exit 1
  fi
  sleep 3
  current=$(timeout 8 adb shell pidof system_server 2>/dev/null | tr -d '\r' || true)
  if [[ "$previous" != "$current" ]]; then ready=0; previous=$current; fi
  # getprop runs inside the guest.
  # shellcheck disable=SC2016
  if [[ $current =~ ^[0-9]+$ ]] && timeout 8 adb shell '
    test "$(getprop sys.boot_completed)" = 1 &&
    service check window | grep -q ": found" &&
    service check input | grep -q ": found" &&
    pm path android | grep -q "^package:" &&
    settings get global device_provisioned | grep -q "^1"
  ' 2>/dev/null; then
    ready=$((ready+1))
  else ready=0; fi
done
echo "Stable API ${API} guest"
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell svc power stayon true
adb shell wm size 720x1280
adb shell wm density 240
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
