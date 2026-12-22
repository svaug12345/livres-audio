set -eux
adb root; sleep 3; adb wait-for-device
P=com.svaug.livresaudio; rm -rf resultats; mkdir -p resultats
adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton; sleep 6
for t in 1156x2510 1156x1400; do
  adb shell wm size $t; adb shell wm density 480; sleep 8
  for v in ancien nouveau; do
    adb install -r -g $v.apk
    adb shell am force-stop $P
    adb shell am start -W -n $P/.StatsActivity --es sheet long; sleep 6
    adb exec-out screencap -p > resultats/$t-$v.png
  done
done
