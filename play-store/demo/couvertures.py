"""
Couvertures de démonstration pour les captures du Play Store.

Les livres sont INVENTÉS (titres, auteurs, dessins) : on évite ainsi tout problème
de droits d'auteur sur les captures publiées. Chaque couverture est un petit dessin
vectoriel (SVG) converti en JPEG 600 × 900 (format affiche 2:3, comme dans l'appli).

Lancement :  pip install cairosvg  puis  python couvertures.py
Les images arrivent dans le dossier couvertures/ à côté de ce script.
"""
import pathlib
import cairosvg

DOSSIER = pathlib.Path(__file__).parent / "couvertures"
DOSSIER.mkdir(exist_ok=True)

# Police : DejaVu existe partout (sur GitHub comme ici) ; Manrope si elle est installée
POLICE = "Manrope, 'DejaVu Sans', sans-serif"
SERIF = "'DejaVu Serif', Georgia, serif"


def couverture(nom, fond1, fond2, dessin, titre, auteur, couleur_titre="#ffffff", serif=True):
    """Assemble une couverture : dégradé de fond + dessin + titre (sur 1 ou 2 lignes) + auteur."""
    lignes = titre.split("|")                      # « | » = retour à la ligne dans le titre
    y0 = 640 if len(lignes) == 1 else 610
    textes = "".join(
        f'<text x="300" y="{y0 + i * 70}" text-anchor="middle" font-family="{SERIF if serif else POLICE}" '
        f'font-weight="700" font-size="58" fill="{couleur_titre}">{l}</text>'
        for i, l in enumerate(lignes)
    )
    svg = f'''<svg xmlns="http://www.w3.org/2000/svg" width="600" height="900" viewBox="0 0 600 900">
<defs>
  <linearGradient id="fond" x1="0" y1="0" x2="0" y2="1">
    <stop offset="0" stop-color="{fond1}"/><stop offset="1" stop-color="{fond2}"/>
  </linearGradient>
  <linearGradient id="voile" x1="0" y1="0" x2="0" y2="1">
    <stop offset="0" stop-color="#000" stop-opacity="0"/><stop offset="1" stop-color="#000" stop-opacity=".55"/>
  </linearGradient>
</defs>
<rect width="600" height="900" fill="url(#fond)"/>
{dessin}
<rect y="480" width="600" height="420" fill="url(#voile)"/>
{textes}
<text x="300" y="820" text-anchor="middle" font-family="{POLICE}" font-size="26"
      letter-spacing="4" fill="#ffffff" fill-opacity=".85">{auteur.upper()}</text>
</svg>'''
    png = cairosvg.svg2png(bytestring=svg.encode(), output_width=600, output_height=900)
    # JPEG plus léger que PNG pour une photo-couverture (Pillow fait la conversion)
    from PIL import Image
    import io
    Image.open(io.BytesIO(png)).convert("RGB").save(DOSSIER / f"{nom}.jpg", quality=90)


# ---------- Les dessins (formes simples : cercles, polygones, chemins) ----------

phare = '''
<circle cx="430" cy="170" r="60" fill="#f3e9c6" opacity=".9"/>
<g fill="#ffffff" opacity=".12"><ellipse cx="150" cy="300" rx="260" ry="40"/><ellipse cx="420" cy="380" rx="300" ry="34"/></g>
<polygon points="270,520 330,520 318,250 282,250" fill="#e9e4d8"/>
<rect x="282" y="300" width="36" height="22" fill="#b43c3c"/><rect x="278" y="380" width="44" height="22" fill="#b43c3c"/>
<rect x="276" y="215" width="48" height="38" fill="#2a3b44"/><rect x="284" y="222" width="32" height="24" fill="#ffe08a"/>
<polygon points="300,180 270,215 330,215" fill="#2a3b44"/>
<polygon points="316,232 600,170 600,300" fill="#ffe08a" opacity=".25"/>
<path d="M0 520 Q150 470 300 515 T600 505 V900 H0Z" fill="#1d3440"/>
<path d="M0 560 Q160 520 320 560 T600 550 V900 H0Z" fill="#152a33"/>'''

saturne = '''
<g fill="#fff"><circle cx="80" cy="90" r="2"/><circle cx="510" cy="60" r="2.5"/><circle cx="420" cy="200" r="1.5"/>
<circle cx="150" cy="260" r="1.5"/><circle cx="540" cy="330" r="2"/><circle cx="60" cy="400" r="2"/></g>
<circle cx="300" cy="300" r="140" fill="#f0b46a"/>
<path d="M170 290 Q300 240 430 290" stroke="#d98f4a" stroke-width="14" fill="none"/>
<path d="M165 335 Q300 290 435 335" stroke="#e7a15e" stroke-width="10" fill="none"/>
<ellipse cx="300" cy="310" rx="250" ry="56" fill="none" stroke="#f7dcae" stroke-width="16" transform="rotate(-14 300 310)"/>
<g fill="#3fb98b"><circle cx="210" cy="560" r="44"/><circle cx="270" cy="545" r="58"/><circle cx="350" cy="560" r="48"/><circle cx="410" cy="575" r="34"/></g>
<rect x="0" y="575" width="600" height="325" fill="#2d7f62"/>'''

caravane = '''
<circle cx="300" cy="330" r="120" fill="#ffcf73"/>
<path d="M0 470 Q160 400 320 460 T600 430 V900 H0Z" fill="#d9894a"/>
<path d="M0 520 Q200 470 380 515 T600 500 V900 H0Z" fill="#b4602f"/>
<g fill="#3b2418">
  <path d="M120 470 q10 -40 40 -38 q12 -24 34 -6 q22 -10 30 18 l6 26 h-8 l-6 -18 l-8 30 h-8 l2 -32 h-40 l-4 32 h-8 l0 -34 q-14 4 -20 -10z"/>
  <path d="M250 455 q10 -40 40 -38 q12 -24 34 -6 q22 -10 30 18 l6 26 h-8 l-6 -18 l-8 30 h-8 l2 -32 h-40 l-4 32 h-8 l0 -34 q-14 4 -20 -10z"/>
  <path d="M380 445 q10 -40 40 -38 q12 -24 34 -6 q22 -10 30 18 l6 26 h-8 l-6 -18 l-8 30 h-8 l2 -32 h-40 l-4 32 h-8 l0 -34 q-14 4 -20 -10z"/>
</g>'''

chat = '''
<rect x="0" y="380" width="600" height="20" fill="#3a3f5c"/>
<g fill="#2b2f48"><rect x="40" y="250" width="90" height="130"/><rect x="460" y="220" width="100" height="160"/><rect x="150" y="290" width="60" height="90"/></g>
<g fill="#ffd36b"><rect x="60" y="270" width="18" height="22"/><rect x="95" y="310" width="18" height="22"/><rect x="480" y="250" width="20" height="24"/><rect x="520" y="300" width="20" height="24"/></g>
<circle cx="470" cy="120" r="50" fill="#fff4cf"/>
<g fill="#151726">
  <ellipse cx="300" cy="330" rx="70" ry="52"/><circle cx="300" cy="262" r="44"/>
  <polygon points="266,236 272,196 292,228"/><polygon points="334,236 328,196 308,228"/>
  <path d="M362 350 q70 -10 60 -80" stroke="#151726" stroke-width="14" fill="none" stroke-linecap="round"/>
</g>
<g fill="#9be37a"><ellipse cx="284" cy="262" rx="7" ry="9"/><ellipse cx="316" cy="262" rx="7" ry="9"/></g>'''

horloger = '''
<g fill="none" stroke="#e8c07a" stroke-width="10" opacity=".9">
  <circle cx="300" cy="290" r="150"/><circle cx="300" cy="290" r="120" stroke-width="3"/>
</g>
<g stroke="#e8c07a" stroke-width="6" stroke-linecap="round">
  <line x1="300" y1="290" x2="300" y2="190"/><line x1="300" y1="290" x2="370" y2="320"/>
</g>
<circle cx="300" cy="290" r="10" fill="#e8c07a"/>
<g fill="#e8c07a">
  <rect x="296" y="150" width="8" height="22"/><rect x="296" y="408" width="8" height="22"/>
  <rect x="160" y="286" width="22" height="8"/><rect x="418" y="286" width="22" height="8"/>
</g>
<g fill="none" stroke="#c99a52" stroke-width="8" opacity=".5">
  <circle cx="110" cy="130" r="50" stroke-dasharray="12 8"/><circle cx="500" cy="470" r="70" stroke-dasharray="14 9"/>
</g>'''

europa = '''
<g fill="#fff"><circle cx="90" cy="70" r="2"/><circle cx="520" cy="110" r="2"/><circle cx="380" cy="40" r="1.5"/><circle cx="200" cy="150" r="1.5"/></g>
<circle cx="480" cy="160" r="90" fill="#e7b37b" opacity=".85"/>
<path d="M0 360 L120 300 L210 340 L330 280 L460 330 L600 290 V900 H0Z" fill="#cfe7f2"/>
<g stroke="#8fbfd4" stroke-width="4" fill="none"><path d="M40 420 L160 380 L260 430"/><path d="M330 400 L450 370 L560 420"/></g>
<path d="M0 470 H600 V900 H0Z" fill="#14435c"/>
<g fill="#7fe0ff" opacity=".8"><circle cx="200" cy="540" r="6"/><circle cx="380" cy="600" r="4"/><circle cx="300" cy="520" r="3"/></g>'''

ile = '''
<circle cx="140" cy="150" r="70" fill="#fff1c9"/>
<g fill="none" stroke="#ffffff" stroke-width="5" stroke-linecap="round">
  <path d="M380 140 q15 -15 30 0 q15 -15 30 0"/><path d="M450 200 q12 -12 24 0 q12 -12 24 0"/>
</g>
<path d="M120 470 Q300 330 480 470Z" fill="#4c8f5a"/>
<path d="M300 380 v-90" stroke="#5b3b22" stroke-width="10"/>
<path d="M300 290 q-60 -10 -90 30 M300 290 q60 -10 90 30 M300 290 q-30 -50 -70 -50 M300 290 q30 -50 70 -50" stroke="#2f6b3c" stroke-width="14" fill="none" stroke-linecap="round"/>
<rect y="470" width="600" height="430" fill="#1b5f80"/>
<g stroke="#9fd8ee" stroke-width="4" opacity=".6"><path d="M60 520 h80"/><path d="M380 560 h120"/><path d="M200 610 h90"/></g>'''

contes = '''
<circle cx="300" cy="250" r="110" fill="#fff4cf"/>
<circle cx="345" cy="220" r="100" fill="#3b2a68"/>
<g fill="#ffe7a3"><path d="M120 120 l8 18 l20 2 l-15 13 l5 20 l-18 -11 l-18 11 l5 -20 l-15 -13 l20 -2z"/>
<path d="M470 380 l6 13 l14 1 l-11 9 l4 14 l-13 -8 l-13 8 l4 -14 l-11 -9 l14 -1z"/>
<circle cx="500" cy="120" r="4"/><circle cx="90" cy="330" r="3"/><circle cx="420" cy="90" r="3"/></g>
<path d="M150 470 h300 v20 h-300z M160 470 q70 -40 140 0 q70 -40 140 0" fill="#f2e6d0"/>'''

brigade = '''
<rect x="0" y="0" width="600" height="900" fill="#0b1d2b" opacity=".2"/>
<g fill="#1c2f3e"><rect x="30" y="200" width="120" height="300"/><rect x="170" y="140" width="90" height="360"/><rect x="420" y="180" width="150" height="320"/></g>
<g fill="#ffb347" opacity=".9"><rect x="50" y="230" width="16" height="20"/><rect x="100" y="300" width="16" height="20"/><rect x="190" y="180" width="16" height="20"/><rect x="450" y="220" width="16" height="20"/><rect x="520" y="300" width="16" height="20"/></g>
<path d="M290 500 L300 330 L310 500Z" fill="#c9d6df"/>
<rect x="250" y="440" width="100" height="16" fill="#c9d6df"/>
<path d="M0 500 H600 V900 H0Z" fill="#0e2433"/>
<g stroke="#ffb347" stroke-width="3" opacity=".5"><path d="M60 540 h60"/><path d="M200 580 h80"/><path d="M420 550 h90"/></g>'''

LIVRES = [
    ("phare-des-brumes", "#5b7a8a", "#22323b", phare, "Le Phare|des Brumes", "Élise Marchal"),
    ("jardins-de-saturne", "#1b1f3b", "#2b4b6b", saturne, "Les Jardins|de Saturne", "Hugo Vallerand"),
    ("derniere-caravane", "#f4a35b", "#7a3b1e", caravane, "La Dernière|Caravane", "Nadia Ferrat"),
    ("chat-de-gouttiere", "#30355a", "#181a2e", chat, "Mémoires d'un|chat de gouttière", "Paul Brémont"),
    ("horloger", "#4a2f24", "#1e1410", horloger, "L'Horloger|de Prague", "Anne Kovář"),
    ("europa", "#0b1430", "#1e4f73", europa, "Sous la glace|d'Europa", "Lucas Ternier"),
    ("ile-aux-mouettes", "#8fd0e6", "#2b7ea6", ile, "L'Île aux|Mouettes", "Claire Doisneau"),
    ("contes-du-soir", "#2d2156", "#120c2a", contes, "Contes|du soir", "Mamie Odette"),
    ("brigade-du-port", "#3b5568", "#0e1f2b", brigade, "Brigade|du Port", "Saison 1"),
]

if __name__ == "__main__":
    for nom, f1, f2, dessin, titre, auteur in LIVRES:
        couverture(nom, f1, f2, dessin, titre.replace("'", "&#39;"), auteur)
        print("✓", nom)
