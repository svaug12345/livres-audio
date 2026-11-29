"""
Prépare une bibliothèque de DÉMONSTRATION pour les captures du Play Store.

L'appli range sa bibliothèque dans deux fichiers de son stockage privé :
  - files/library.json          : la liste des livres (dossier, titre, couverture, fichiers + durées)
  - shared_prefs/livres_audio.xml : la progression, les rubriques, les stats, les personnages…
Ce script fabrique ces deux fichiers ; captures.sh les copie ensuite dans le téléphone virtuel
(émulateur Android de GitHub Actions) avant d'ouvrir l'appli et de la photographier.

Tout est inventé : titres, auteurs, personnages. Les fichiers audio sont du silence
(fabriqués par ffmpeg dans captures.sh), seuls les noms et les durées comptent pour l'affichage.

Lancement :  python preparer.py <dossier de sortie>
"""
import json
import sys
import time
import pathlib
from datetime import date, timedelta
from xml.sax.saxutils import escape, quoteattr

PKG = "com.svaug.livresaudio"
BASE = f"file:///data/user/0/{PKG}/files"      # stockage privé de l'appli dans le téléphone
MIN = 60_000                                   # une minute en millisecondes
NOW = int(time.time() * 1000)

# (dossier, titre du dossier, couverture, rubrique, nombre de fichiers, durée moyenne en min, préfixe des fichiers)
LIVRES = [
    ("phare-des-brumes", "L - Le Phare des Brumes", "phare-des-brumes", "BOOK", 18, 32, "Chapitre"),
    ("jardins-de-saturne", "L - Les Jardins de Saturne", "jardins-de-saturne", "BOOK", 24, 28, "Chapitre"),
    ("derniere-caravane", "L - La Dernière Caravane", "derniere-caravane", "BOOK", 15, 35, "Partie"),
    ("chat-de-gouttiere", "L - Mémoires d'un chat de gouttière", "chat-de-gouttiere", "BOOK", 12, 22, "Chapitre"),
    ("horloger", "L - L'Horloger de Prague", "horloger", "BOOK", 20, 30, "Chapitre"),
    ("europa", "L - Sous la glace d'Europa", "europa", "BOOK", 16, 33, "Chapitre"),
    ("ile-aux-mouettes", "L - L'Île aux Mouettes", "ile-aux-mouettes", "BOOK", 10, 26, "Chapitre"),
    ("contes-du-soir", "L - Contes du soir", "contes-du-soir", "BOOK", 14, 12, "Conte"),
    ("brigade-du-port", "S - Brigade du Port - Saison 1 - mp3", "brigade-du-port", "SERIES", 8, 44, "Épisode"),
]

# Le livre ouvert dans le lecteur, et où on en est : fichier n° 7 (index 6), à 14 min 32 s
EN_COURS = "phare-des-brumes"
INDEX, POSITION = 6, 14 * MIN + 32_000

# Avancement des autres livres : (index du fichier, position en min, terminé ?, écouté il y a n jours)
AVANCEMENT = {
    "phare-des-brumes": (INDEX, POSITION / MIN, False, 0),
    "jardins-de-saturne": (17, 9, False, 1),
    "brigade-du-port": (3, 21, False, 2),
    "derniere-caravane": (0, 0, True, 6),
    "horloger": (4, 3, False, 9),
    "chat-de-gouttiere": (0, 0, True, 15),
    "contes-du-soir": (7, 5, False, 20),
}

PERSONNAGES = [
    ("Maëlle Kervran", "Gardienne du phare depuis la mort de son père. Têtue, observatrice, elle tient un carnet de tout ce qu'elle voit en mer."),
    ("Yann Le Goff", "Pêcheur du port de Kerlouan, ami d'enfance de Maëlle. Il a vu la lumière s'éteindre la nuit du naufrage."),
    ("Le capitaine Arzel", "Officier des affaires maritimes envoyé de Brest pour enquêter. Poli, mais il cache la raison de sa venue."),
    ("Madame Riou", "Tient l'épicerie-café du port ; sait tout ce qui se dit au village et le répète volontiers."),
    ("L'inconnu du canot", "Homme recueilli sur la grève après la tempête. Il ne se souvient plus de son nom."),
]


def duree(i, moyenne):
    """Durée en ms du fichier n° i : varie un peu autour de la moyenne (toujours la même d'une fois à l'autre)."""
    return (moyenne * MIN) + ((i * 7919) % 9 - 4) * MIN + (i * 137 % 60) * 1000


def bibliotheque():
    livres = []
    for dossier, titre, couv, _, n, moy, prefixe in LIVRES:
        pistes = [
            {"u": f"{BASE}/demo/{dossier}/{prefixe} {i + 1:02d}.mp3", "n": f"{prefixe} {i + 1:02d}.mp3", "d": duree(i, moy)}
            for i in range(n)
        ]
        livres.append({"id": f"demo:/{dossier}", "title": titre,
                       "cover": f"{BASE}/covers/{couv}.jpg", "tracks": pistes})
    return livres


def reglages():
    """Contenu de shared_prefs/livres_audio.xml (format XML des SharedPreferences d'Android)."""
    lignes = []

    def chaine(nom, valeur):
        lignes.append(f"<string name={quoteattr(nom)}>{escape(valeur)}</string>")

    def entier(genre, nom, valeur):          # genre = int, long ou boolean
        lignes.append(f"<{genre} name={quoteattr(nom)} value=\"{valeur}\" />")

    termines = []
    for dossier, (i, pos, fini, il_y_a) in AVANCEMENT.items():
        bid = f"demo:/{dossier}"
        livre = next(l for l in LIVRES if l[0] == dossier)
        chaine(f"p:{bid}", json.dumps({"i": i, "p": int(pos * MIN), "d": duree(i, livre[5]), "s": 1.0, "f": fini}))
        entier("long", f"t:{bid}", NOW - il_y_a * 86_400_000 - 3_600_000)
        entier("long", f"s:{bid}", int((i + 1) * livre[5] * MIN * 0.9))       # temps écouté (statistiques)
        if fini:
            entier("int", f"n:{bid}", 2 if dossier == "chat-de-gouttiere" else 1)   # « Lu 2× » pour le chat
            termines.append({"id": bid, "t": NOW - il_y_a * 86_400_000})
    chaine("done", json.dumps(termines))

    for dossier, _, _, rubrique, *_ in LIVRES:
        chaine(f"k:demo:/{dossier}", rubrique)

    # Temps écouté par jour sur 6 semaines : des soirées de 20 min à 1 h 50
    jours = {}
    for d in range(42):
        jour = (date.today() - timedelta(days=d)).isoformat()
        minutes = [0, 35, 62, 48, 110, 25, 74, 90, 0, 55, 41, 83, 67, 30][d % 14]
        if minutes:
            jours[jour] = minutes * MIN
    chaine("days", json.dumps(jours))

    # Personnages du livre en cours (comme si l'IA les avait déjà trouvés)
    bid = f"demo:/{EN_COURS}"
    chaine(f"ch:{bid}", json.dumps([{"n": n, "d": d} for n, d in PERSONNAGES], ensure_ascii=False))
    entier("long", f"chT:{bid}", NOW - 2 * 3_600_000)
    chaine(f"chF:{bid}", "Chapitre 07.mp3")

    # Dossier du téléphone « déjà choisi » : sinon la bibliothèque ouvrirait le sélecteur de dossier
    # d'Android par-dessus la capture. Il n'est relu qu'en touchant ↻ (on n'y touche pas).
    chaine("root", "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks")
    chaine("current", bid)                    # livre ouvert dans le lecteur
    chaine("tab_key", "BOOK")                 # onglet « Livres » de la bibliothèque
    entier("boolean", "grid", "true")         # bibliothèque en grille d'affiches
    entier("int", "sleep", 30)                # minuteur de sommeil réglé sur 30 min
    entier("int", "sort", 0)                  # tri : écoutés récemment d'abord

    return "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n    " + "\n    ".join(lignes) + "\n</map>\n"


if __name__ == "__main__":
    sortie = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else "sortie")
    sortie.mkdir(parents=True, exist_ok=True)
    (sortie / "library.json").write_text(json.dumps(bibliotheque(), ensure_ascii=False), encoding="utf-8")
    (sortie / "livres_audio.xml").write_text(reglages(), encoding="utf-8")
    # Liste des fichiers audio à fabriquer pour le livre en cours : « nom|durée en secondes »
    livre = next(l for l in LIVRES if l[0] == EN_COURS)
    with open(sortie / "pistes.txt", "w", encoding="utf-8") as f:
        for i in range(livre[4]):
            f.write(f"{livre[6]} {i + 1:02d}.mp3|{duree(i, livre[5]) // 1000}\n")
    print("Bibliothèque de démonstration prête dans", sortie)
