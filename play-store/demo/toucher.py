"""
Trouve où toucher l'écran pour appuyer sur un bouton de l'appli.

`adb shell uiautomator dump` photographie l'arbre des éléments affichés (XML) :
chaque élément a son identifiant (resource-id, ex. « com.svaug.livresaudio:id/btnPlay »),
son texte et ses limites à l'écran « [gauche,haut][droite,bas] ».
Ce script cherche l'élément voulu (par identifiant ou par texte) et affiche le CENTRE
de ses limites : « x y », à passer ensuite à `adb shell input tap x y`.

Usage :  python toucher.py ui.xml btnPlay        (identifiant)
         python toucher.py ui.xml "texte:30 min" (texte affiché)
"""
import re
import sys
import xml.etree.ElementTree as ET

fichier, cible = sys.argv[1], sys.argv[2]
for noeud in ET.parse(fichier).iter("node"):
    if cible.startswith("texte:"):
        trouve = noeud.get("text", "").strip() == cible[6:]
    else:
        trouve = noeud.get("resource-id", "").endswith(":id/" + cible)
    if trouve:
        g, h, d, b = map(int, re.findall(r"\d+", noeud.get("bounds")))
        print((g + d) // 2, (h + b) // 2)
        sys.exit(0)
sys.exit(f"élément « {cible} » introuvable à l'écran")
