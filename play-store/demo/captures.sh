#!/usr/bin/env bash
# =====================================================================
# Captures d'écran du Play Store, prises dans un téléphone virtuel
# (émulateur Android lancé par .github/workflows/captures.yml).
#
#   1. fabrique la bibliothèque de démonstration (preparer.py) et des MP3 de silence (ffmpeg)
#   2. installe l'appli, puis copie la démo dans son stockage privé
#      (possible car l'émulateur « google_apis » autorise adb root)
#   3. ouvre chaque écran, appuie sur les boutons (toucher.py) et photographie
#
# Usage : captures.sh <apk> <dossier des captures>
# =====================================================================
set -euo pipefail

APK="$1"
SORTIE="$2"
PKG=com.svaug.livresaudio
DEMO="$(dirname "$0")"
DATA=/data/data/$PKG
mkdir -p "$SORTIE"

# ---------- 1. Données de démonstration ----------
python3 "$DEMO/preparer.py" /tmp/demo
mkdir -p /tmp/demo/audio
# Un MP3 de silence (-nostdin : sinon ffmpeg lit la liste des chapitres à la place de la boucle)
# Un MP3 de silence par chapitre du livre en cours, à la bonne durée (8 kb/s : quelques Mo en tout)
while IFS='|' read -r nom secondes; do
  ffmpeg -nostdin -loglevel error -y -f lavfi -i anullsrc=r=8000:cl=mono -t "$secondes" -b:a 8k "/tmp/demo/audio/$nom"
done < /tmp/demo/pistes.txt

# ---------- Petits outils ----------
photo() {   # photo <nom> : capture l'écran en PNG
  sleep "${2:-2}"
  adb exec-out screencap -p > "$SORTIE/$1.png"
  echo "📸 $1"
}
lire_ecran() { # lire_ecran <fichier> : photographie l'arbre des éléments affichés (XML)
  adb shell rm -f /sdcard/ui.xml
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null
  adb pull /sdcard/ui.xml "$1" > /dev/null
}
toucher() { # toucher <identifiant ou texte:…> [arbre déjà lu] : appuie sur un élément de l'écran
  local arbre="${2:-}" xy
  if [ -z "$arbre" ]; then arbre=/tmp/ui.xml; lire_ecran $arbre; fi
  xy=$(python3 "$DEMO/toucher.py" "$arbre" "$1")   # échoue (et arrête le script) si l'élément manque
  adb shell input tap $xy
}

# ---------- 2. Installation et copie de la démo ----------
adb root
sleep 3
adb wait-for-device
# Téléphone en français : on change la langue puis on relance l'interface d'Android (stop / start).
# (L'option -change-locale de l'émulateur faisait échouer le lancement sur GitHub.)
adb shell "setprop persist.sys.locale fr-FR; stop; start"
sleep 10
until adb shell pm path android > /dev/null 2>&1 && \
      adb shell dumpsys window 2>/dev/null | grep -q mCurrentFocus; do sleep 3; done
sleep 15
adb shell input keyevent 82              # déverrouille l'écran

adb install -r -g "$APK"                 # -g : accorde d'office les autorisations (notifications)
adb shell cmd uimode night yes           # thème sombre, comme l'appli

# Pas de premier lancement « à vide » : l'appli ouvrirait le sélecteur de dossier d'Android.
# Son dossier privé existe dès l'installation ; on y crée nous-mêmes files/ et shared_prefs/.
adb shell mkdir -p $DATA/files/covers $DATA/files/demo/phare-des-brumes $DATA/shared_prefs
adb push "$DEMO/couvertures/." $DATA/files/covers/
adb push /tmp/demo/audio/. $DATA/files/demo/phare-des-brumes/
adb push /tmp/demo/library.json $DATA/files/library.json
adb push /tmp/demo/livres_audio.xml $DATA/shared_prefs/livres_audio.xml
# Les fichiers copiés appartiennent à root : on les rend à l'utilisateur Linux de l'appli
PROPRIO=$(adb shell stat -c %U $DATA | tr -d '\r')
adb shell chown -R "$PROPRIO:$PROPRIO" $DATA/files $DATA/shared_prefs
adb shell restorecon -R $DATA

# Barre d'état « propre » (mode démo d'Android) : 21:30, batterie et réseau pleins, pas de notifications
adb shell settings put global sysui_demo_allowed 1
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" > /dev/null; }
demo enter
demo clock -e hhmm 2130
demo battery -e level 86 -e plugged false
demo network -e wifi show -e level 4
demo network -e mobile show -e datatype none -e level 4
demo notifications -e visible false

# ---------- 3. Les écrans ----------
adb shell am start -W -n $PKG/.MainActivity
sleep 5
# Pendant la lecture, l'écran bouge sans arrêt et uiautomator ne sait plus le lire
# (« could not get idle state ») : on repère donc les boutons du lecteur AVANT de lancer la lecture.
lire_ecran /tmp/lecteur.xml
toucher btnPlay /tmp/lecteur.xml                         # lecture : bouton pause, minuteur qui décompte
photo 01-lecteur 4

toucher btnTimer /tmp/lecteur.xml
photo 05-minuteur
adb shell input keyevent KEYCODE_BACK

toucher btnLibrary /tmp/lecteur.xml
photo 02-bibliotheque-grille 4
toucher btnView                          # passe en liste
photo 03-bibliotheque-liste 3
adb shell input keyevent KEYCODE_BACK

adb shell am start -W -n $PKG/.CharactersActivity --es book_id "demo:/phare-des-brumes" --ei track 6
photo 04-personnages 3
adb shell input keyevent KEYCODE_BACK

adb shell am start -W -n $PKG/.StatsActivity
photo 06-statistiques 3
adb shell input keyevent KEYCODE_BACK

sleep 2
toucher btnMore /tmp/lecteur.xml         # menu ⋮ du lecteur
photo 07-menu
adb shell input keyevent KEYCODE_BACK

ls -la "$SORTIE"
