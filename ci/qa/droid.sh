#!/usr/bin/env bash
# Starts a real Android in a container. On GitHub's ARM machines it runs the same machine code as a phone does.
set -e
getconf PAGESIZE; uname -r; lscpu | grep "Model name"
sudo modprobe binder_linux devices="binder,hwbinder,vndbinder"
sudo mkdir -p /dev/binderfs; mountpoint -q /dev/binderfs || sudo mount -t binder binder /dev/binderfs
which adb >/dev/null || { sudo apt-get update -q >/dev/null 2>&1; sudo apt-get install -y -q adb >/dev/null 2>&1; }
docker run -d --privileged --name droid -p 5555:5555 redroid/redroid:15.0.0_64only-latest androidboot.redroid_width=1080 androidboot.redroid_height=2340 \
  androidboot.redroid_dpi=420 androidboot.redroid_fps=30 androidboot.redroid_gpu_mode=guest >/dev/null 2>&1
for _ in $(seq 1 60); do
  adb connect localhost:5555 >/dev/null 2>&1 || true
  [ "$(adb -s localhost:5555 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && { echo "Android $(adb shell getprop ro.build.version.release) is up"; exit 0; }
  sleep 2
done
echo "Android did not start"; docker logs droid 2>&1 | tail -20; exit 1
