set -eux
adb root; sleep 3; adb wait-for-device
P=com.svaug.livresaudio; mkdir -p resultats
for nav in threebutton gestural; do
  adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.$nav; sleep 6
  for v in ancien nouveau; do
    adb install -r -g $v.apk
    for m in long court; do
      adb shell am force-stop $P
      adb shell am start -W -n $P/.StatsActivity --es sheet $m; sleep 6
      adb exec-out screencap -p > resultats/api$1-$nav-$v-$m.png
    done
  done
done
