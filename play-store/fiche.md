# Fiche Google Play — Livres audio

Textes à copier dans la Play Console (Développer la présence sur le Play Store → Fiche principale).
Les visuels de ce dossier : `icone-512.png` (icône) et `banniere-1024x500.png` (image de présentation).
Les captures d'écran (au moins 2, format téléphone) sont à faire sur le téléphone.

## Nom de l'appli (30 caractères max)
Livres audio

## Description courte (80 caractères max)
Lecteur de livres audio simple : reprise exacte, minuteur, widget, NAS et IA.

## Description complète (4000 caractères max)
Livres audio est un lecteur pensé pour écouter de longues histoires : livres audio, séries ou films convertis en son, spectacles… Choisis un dossier sur ton téléphone : chaque sous-dossier devient un livre, avec sa couverture.

▶ L'écoute reprend toujours au bon endroit
• Position mémorisée pour chaque livre, avec un petit retour de 10 secondes à la reprise
• Vitesse de lecture propre à chaque livre
• Temps restant dans le fichier et dans tout le livre, pourcentage écouté

▶ Fait pour s'endormir en écoutant
• Minuteur de sommeil avec fondu du son
• Secoue le téléphone pour relancer quelques minutes de plus
• Bouton de sur-volume pour les passages trop faibles

▶ Une bibliothèque claire
• Grandes affiches, vue liste ou grille
• Rubriques Série, Film, Stand-up et Autre
• Couverture à changer depuis la galerie ou une recherche d'image
• Statistiques d'écoute

▶ Partout dans le téléphone
• Commandes dans la notification, sur l'écran verrouillé et avec les boutons du casque
• Pause automatique quand le casque se déconnecte
• Widget pour l'écran d'accueil

▶ Options pour aller plus loin (facultatives)
• Lecture directe depuis ton NAS (WebDAV)
• Avec ta propre clé d'API Claude : résumé de là où tu en es, liste des personnages et réponses à tes questions, sans rien dévoiler de la suite

Sans publicité, sans compte, sans suivi. Tes fichiers restent sur ton téléphone. L'appli ne fournit aucun contenu : elle lit les fichiers que tu possèdes.

## Catégorie
Applications → Livres et références (ou Musique et audio)

## Retours des testeurs (test fermé → accès à la production)
Texte pour la question de la Play Console « Quelles modifications avez-vous apportées suite aux commentaires des testeurs ? ».
Préparé le 7 déc. 2026 à partir de l'historique Git : v1.9.5 (première version sur Google Play, 29 nov. 2026) → v1.13.0, soit 15 mises à jour.
À compléter à chaque nouvelle version (voir `git log` et les « Nouveautés » du README).

### Version complète
Les retours des testeurs pendant le test fermé ont conduit à 15 mises à jour (v1.9.5 → v1.13.0) :
- Navigation dans le livre : ajout de marque-pages (appui pour poser, appui long pour la liste), affichés en pourcentage du livre avec le minutage. Les boutons ±10 s et ±1 min passent maintenant d'un chapitre à l'autre.
- Bibliothèque : ajout d'une recherche. Changer de livre ne relance plus la lecture toute seule.
- Minuteur de sommeil : 30 minutes par défaut, et l'appli retient le dernier choix, y compris « fin du fichier ».
- Résumés par IA : ils portent sur le passage écouté juste avant l'arrêt, sont rédigés en paragraphes avec une partie « À retenir », et indiquent où on en est dans le livre en pourcentage. Un bouton de résumé est accessible directement à côté du marque-page.
- Personnages par IA : la liste ne contient plus de doublons.
- Fiabilité : une animation montre que l'IA travaille, et l'appli réessaie automatiquement si la connexion coupe.
- Mises à jour : on peut vérifier s'il existe une nouvelle version depuis les Réglages, le menu et l'écran À propos.

### Version courte
Les retours des testeurs ont mené à 15 mises à jour : marque-pages, recherche dans la bibliothèque, minuteur de sommeil qui retient le dernier choix, boutons ±10 s qui passent d'un chapitre à l'autre, résumés IA plus pertinents (centrés sur le dernier passage écouté, avec la progression en %), personnages sans doublons, reprise automatique si la connexion coupe, et vérification des mises à jour dans l'appli.

## Coordonnées
E-mail de contact : (ton adresse, obligatoire et visible publiquement — une adresse @baiji.fr est possible)
Site web : https://baiji.fr
Politique de confidentialité : https://baiji.fr/livres-audio/confidentialite.html
