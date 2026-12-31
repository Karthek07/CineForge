#!/bin/bash
# Makes Android wait 12 times longer before it calls something "not responding" (software graphics on a build server are slow).
adb root; sleep 3; adb wait-for-device
adb shell setprop ro.hw_timeout_multiplier 12
adb shell stop; sleep 2; adb shell setprop sys.boot_completed 0; adb shell setprop dev.bootcomplete 0; adb shell start
for i in $(seq 1 90); do sleep 2; [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; done
sleep 5; echo "time limits x $(adb shell getprop ro.hw_timeout_multiplier), started after $((i * 2)) s"
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0; adb shell settings put global animator_duration_scale 0
adb shell input keyevent 82; true
