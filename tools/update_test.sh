#!/bin/bash
# Emulator: the installed app updates itself to a newer build (UpdateTest#install), then is opened again.
P=com.cineforge.app
ver() { adb shell dumpsys package $P | grep -m1 versionCode= | sed 's/.*versionCode=\([0-9]*\).*/\1/'; }
adb uninstall $P >/dev/null 2>&1; adb uninstall $P.test >/dev/null 2>&1
adb install -g /tmp/up/old.apk | tail -1; adb install -g /tmp/up/test.apk | tail -1
adb shell settings put global hide_error_dialogs 1; adb shell appops set $P REQUEST_INSTALL_PACKAGES allow
echo "UPDATE before: $(ver)"
adb shell am instrument -w -e class $P.UpdateTest#install $P.test/androidx.test.runner.AndroidJUnitRunner > /tmp/up/ins.txt 2>&1 &
for i in $(seq 1 90); do sleep 3; V=$(ver); [ "$V" = 99999 ] && break; grep -q "OK (\|FAILURES\|Process crashed" /tmp/up/ins.txt && sleep 6 && break
  if [ $((i % 20)) = 0 ]; then adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; echo "UPDATE screen: $(adb shell cat /sdcard/u.xml | grep -o 'text="[^"]\+"' | head -12 | tr '\n' ' ')"; fi; done
echo "UPDATE after: $(ver) ($((i * 3)) s)"; tail -4 /tmp/up/ins.txt
sleep 5; echo "UPDATE notice: $(adb shell dumpsys notification --noredact | grep -o 'Amarudu was updated to [0-9.]*' | head -1)"
echo "UPDATE left over: $(adb shell ls /sdcard/Android/data/$P/files/update 2>/dev/null | wc -l)"
adb shell am start -n $P/.MainActivity >/dev/null; sleep 12; adb shell am force-stop com.google.android.apps.nexuslauncher; sleep 3
echo "UPDATE projects kept: $(adb shell run-as $P grep -rl 'Before the update' files 2>/dev/null | wc -l)"
adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; echo "UPDATE home: $(adb shell cat /sdcard/u.xml | grep -o 'text="[^"]\+"' | head -30 | tr '\n' ' ')"
echo "UPDATE server: $(tr '\n' ';' < /tmp/up/www.log)"
