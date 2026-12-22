# Livres audio

Lecteur de livres audio pour Android, inspiré de Smart AudioBook Player.

## Principe
- On choisit **un dossier racine** sur le téléphone (ex. `Audiobooks`).
- **Chaque sous-dossier = un livre ou une série** (ex. `S - Hacks (2021) - mp3`). Les sous-sous-dossiers (`Saison 1`, `CD 2`…) sont inclus.
- Jaquette : `cover.jpg` / `folder.jpg` / première image du dossier, sinon la pochette intégrée au premier MP3.
- La position est **mémorisée pour chaque livre** (fichier + seconde + vitesse).

## Fonctions
- Lecture en arrière-plan, notification, écran verrouillé, boutons du casque Bluetooth
- Pause automatique si le casque se déconnecte ; recule de 5 s à la reprise après plus d'1 min de pause
- -1 min / -10 s / +10 s / +1 min, fichier précédent / suivant, liste des fichiers
- Vitesse de 0,75x à 2,5x (par livre)
- Minuteur de sommeil (5 à 90 min ou fin du fichier) avec fondu du son
- Verrouillage de l'écran (pour la poche)
- Appui long sur un livre : reprendre ou recommencer

## Nouveautés v1.1.0
- Couleurs de la charte SV (icône teal #0f7c7b)
- Bibliothèque en cartes, onglets En cours / Nouveaux / Terminés / Tous / Masqués
- Changer la couverture : Google Images intégré (appui long sur l'image) ou galerie
- Temps restant dans le livre (ajusté à la vitesse) et durée totale
- Minuteur relancé à chaque lecture, secouer le téléphone = relancer, fondu sur la dernière minute + bip
- Masquer un livre, compteur de lectures complètes (« Lu 2× »)

## Nouveautés v1.19.1
- Panneau des réponses de l'IA (« Jusqu'ici »…) : les boutons Écouter / Actualiser / Fermer restent toujours visibles, même avec un long résumé

## Nouveautés v1.19.0
- **Supprimer un livre** (appui long → Supprimer) : retirer de la bibliothèque en gardant les fichiers, ou effacer les fichiers du téléphone (double confirmation). Livres du NAS : retirés de la bibliothèque, les fichiers du NAS ne sont jamais touchés.
- **Section « Lus »** en bas de chaque onglet : les livres terminés y descendent automatiquement ; un appui sur son titre la replie ou la déplie (mémorisé).

## Nouveautés v1.18.2
- Personnages : avec un livre numérique (EPUB) associé, l'IA s'appuie sur le vrai texte entendu (et corrige les descriptions de la liste qui le contredisent, sauf celles ajoutées à la main)

## Nouveautés v1.18.1
- Boutons revus dans toute l'appli : un seul style (coins arrondis, pas de majuscules, couleurs de la charte) — plein teal, teal doux ou contour, jamais gris
- Panneau des réponses de l'IA : les boutons ne passent plus sous la barre de navigation d'Android, et leur texte ne se coupe plus sur deux lignes

## Nouveautés v1.18.0
- **Livre numérique (EPUB)** : pose le .epub dans le dossier du livre (téléphone ou NAS), ou ⋮ → « Associer le livre numérique ». Le texte est extrait une fois et gardé sur le téléphone.
- Résumés ✨ et questions **d'après le vrai texte** : X % de l'audio ≈ X % du texte ; l'IA lit les dernières pages entendues. Les parties déjà dépassées (≈ 8 000 mots) sont résumées une seule fois puis réutilisées.
- ⋮ → Livre numérique → **Suivre la lecture** : la phrase en cours est surlignée et le texte défile tout seul (écran allumé, −10 s, ⏯, 📍 Ici).
- **Où je me suis endormi ?** : les ~40 dernières minutes en texte ; on touche la dernière phrase dont on se souvient, l'écoute repart de là.
- **Recaler** : on touche la phrase qu'on entend ; l'appli retient le décalage audio/texte (plusieurs recalages possibles, interpolés).

## Nouveautés v1.17.1
- Infos du fichier : la page s'ouvre en entier et en haut (elle était coupée), emplacement lisible (« Téléphone › dossier › livre »), et nouvelle partie « Livre complet » : nombre de fichiers, durée totale, taille totale et débit moyen

## Nouveautés v1.17.0
- **Infos du fichier** : appui sur le nom du fichier (sous la jaquette) ou ⋮ → « Infos du fichier » — format, débit, fréquence, mono/stéréo, durée, taille, source (téléphone / NAS), étiquettes ID3, et une note de qualité ★ adaptée aux livres audio

## Nouveautés v1.16.0
- Résumé IA préparé **en arrière-plan** : on peut écouter, avancer, reculer et relire l'ancien résumé pendant la mise à jour
- Couleur des étoiles ✨ : blanches = pas de résumé ou on a avancé, teal clignotant = en préparation, dorées = à jour
- Bandeau « Résumé prêt — Lire » à la fin, et bouton « ✨ Nouveau » si l'ancien résumé est ouvert

## Nouveautés v1.15.0
- **Livre de nuit** (Réglages → 🌙, désactivé par défaut) : pendant les heures de nuit (21 h → 7 h par défaut), une relance (casque, notification, widget, ▶ après plus de 5 min de pause) démarre le livre choisi au lieu du dernier écouté ; le matin, retour au livre de la journée. Un livre choisi à la main dans la bibliothèque est respecté 30 min.
- Personnages : correction de l'erreur « End of input at character 0 » (réponse de l'IA coupée quand la liste devient longue)

## Nouveautés v1.13.0
- Bouton ✨ en haut du lecteur, à côté du marque-page : un appui = résumé IA de ce que j'ai écouté, un appui long = résumé du dernier chapitre

## Nouveautés v1.12.2
- La vérification des mises à jour se lance depuis ⋮ → À propos (bouton « Mises à jour ») plutôt que depuis le menu

## Nouveautés v1.12.1
- « Vérifier les mises à jour » aussi dans le menu ⋮ du lecteur (groupe Appli)

## Nouveautés v1.12.0
- Réglages → « Vérifier les mises à jour » : via Google Play si l'appli vient du Play Store, sinon via la dernière release GitHub

## Nouveautés v1.11.10
- Boutons -1 min / -10 s / +10 s / +1 min : ils traversent les chapitres (fichier précédent / suivant) au lieu de s'arrêter

## Nouveautés v1.9.5
- Première version envoyée automatiquement sur Google Play (test fermé) par GitHub Actions

## Nouveautés v1.9.4
- Changer de livre pendant la lecture ne lance plus le nouveau livre : il attend l'appui sur ▶

## Nouveautés v1.9.3
- Choisir un livre ne lance plus la lecture (le son d'une autre appli continue)
- Pause automatique quand une autre appli joue du son (même sans demander le focus audio)

## Nouveautés v1.9.2
- Affiche du lecteur aux coins arrondis

## Nouveautés v1.9.1
- NAS : dans un dossier choisi, chaque (sous-)dossier contenant de l'audio devient un livre à part ; retrait livre par livre (ne revient pas à l'actualisation)

## Nouveautés v1.9.0 (préparation Google Play)
- Cible Android 16 (API 36), exigée par Google Play pour toute nouvelle appli ; plugin Android 8.9.3, Gradle 8.11.1
- Retour « prédictif » d'Android 16 : la recherche de couverture recule dans la page avec un OnBackPressedCallback
- GitHub Actions fabrique aussi l'AAB (`LivresAudio-vX-GooglePlay.aab`), seul format accepté par Google Play
- Dossier `play-store/` : icône 512 px, bannière 1024×500, textes de la fiche
- Politique de confidentialité : https://baiji.fr/livres-audio/confidentialite.html

## Nouveautés v1.9.1
- NAS : dans un dossier choisi, chaque (sous-)dossier contenant de l'audio devient un livre à part ; retrait livre par livre (ne revient pas à l'actualisation)

## Nouveautés v1.9.0
- NAS : plus d'analyse automatique ; on parcourt le NAS et on ajoute ses livres dossier par dossier (sous-dossiers inclus)
- Onglet « À trier » : garder (dans la rubrique de son choix) ou retirer chaque dossier ajouté
- Téléchargement des livres du NAS sur le téléphone (écoute hors ligne), suppression de la copie

## Nouveautés v1.8.1
- NAS : test de connexion détaillé (message clair pour chaque problème), correction auto de l'adresse et des dossiers (/volume1/…)

## Nouveautés v1.8.0
- Durée estimée (≈) quand certains fichiers n'ont pas encore donné leur durée ; % écouté dans le lecteur et la bibliothèque
- Bibliothèque : vue grille 2 colonnes centrée sur les affiches (bouton ▦ / ☰), affiches plus grandes en liste
- Résumés et personnages gardés en mémoire, bouton « ↻ Actualiser »
- Une seule option « Poser une question » avec un picto 🎤 pour dicter

## Nouveautés v1.7.2
- Gemini TTS : consigne « lire mot pour mot » + nouvel essai si le modèle tente de répondre par écrit

## Nouveautés v1.7.1
- Voix Google : si la clé est refusée par Cloud Text-to-Speech (clé AI Studio), bascule automatique sur Gemini TTS (mêmes voix)
- La lecture commence dès le premier morceau prêt

## Nouveautés v1.7.0
- Question à l'IA dictée à voix haute, réponse lue automatiquement
- Bouton « Écouter » sur toutes les réponses et résumés de l'IA (le livre se met en pause pendant la lecture)
- Voix : synthèse du téléphone ou Google Chirp 3 HD (clé Google Cloud, choix parmi 30 voix)

## Nouveautés v1.6.0
- Menus d'options plus compacts
- IA : poser une question libre sur le livre (sans spoiler)

## Nouveautés v1.5.0
- Menu d'options par groupes séparés (Écouter / Présentation / IA / Suivi), aussi dans ⋮ du lecteur
- Changer l'affiche depuis le lecteur
- Stand-up : un spectacle par fichier (désactivable par dossier)

## Nouveautés v1.4.0
- Résumé par l'IA : tout ce qui a été écouté, ou le dernier chapitre (⋮ → Résumé)
- Renommer un livre (appui long → Renommer)
- « IA » à la place de « Claude » dans l'appli

## Nouveautés v1.3.0
- Bouton sur-volume (normal / +6 dB / +12 dB)
- Bibliothèque en onglets Séries / Films / Stand-up / Livres / Autres (+ Masqués)
- Affiche plus grande, temps restant sur une ligne, boutons du bas plus compacts

## Nouveautés v1.2.0
- Bibliothèque en rubriques Séries / Films / Livres / Autres (repliables, rubrique modifiable par appui long), tri récents / A→Z
- Couverture : capture exacte de l'image visée dans Google Images (ou fichier d'origine s'il est plus net)
- Reprise 10 s avant l'arrêt ; temps restant affiché en grand
- Widget (jaquette, lecture/pause, ±30 s), reprise par secousse 30 s après l'arrêt du minuteur
- Statistiques d'écoute ; Claude : personnages sans spoiler et recommandations
- Lecture directe depuis le NAS (WebDAV) — réglages dans ⋮ → Réglages

## Compilation
GitHub Actions compile l'APK à chaque push sur `main` et le publie dans **Releases**.
⚠️ Augmenter `versionCode` / `versionName` dans `app/build.gradle.kts` à chaque mise à jour.

## Fichiers
| Fichier | Rôle |
|---|---|
| `MainActivity.kt` | écran du lecteur |
| `LibraryActivity.kt` | bibliothèque + choix du dossier |
| `PlaybackService.kt` | service de lecture (Media3 / ExoPlayer) |
| `Library.kt` | analyse des dossiers, tri naturel |
| `Models.kt` | livre, progression, sauvegarde, minuteur |
| `Covers.kt` | chargement des jaquettes |
| `CoverSearchActivity.kt` | recherche de couverture (Google Images) |
