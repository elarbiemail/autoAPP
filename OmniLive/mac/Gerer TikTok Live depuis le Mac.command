#!/bin/bash
# Omni Live — gérer la fenêtre TikTok LIVE du téléphone Android depuis le Mac (scrcpy, open source)
cd "$(dirname "$0")"
DIR="$(pwd)/scrcpy"
ARCH="$(uname -m)"; [ "$ARCH" = "arm64" ] && ARCH="aarch64"

if [ ! -x "$DIR/scrcpy" ]; then
  echo "==> Téléchargement de scrcpy (une seule fois)…"
  URL=$(curl -s https://api.github.com/repos/Genymobile/scrcpy/releases/latest \
        | grep -o "https://[^\"]*scrcpy-macos-${ARCH}[^\"]*\.tar\.gz" | head -1)
  if [ -z "$URL" ]; then echo "Impossible de trouver scrcpy pour $ARCH. Installez-le avec : brew install scrcpy"; read -r; exit 1; fi
  mkdir -p "$DIR" && curl -L "$URL" | tar xz -C "$DIR" --strip-components=1
fi
export PATH="$DIR:$PATH"
ADB="$DIR/adb"

clear
echo "================  OMNI LIVE · TikTok LIVE sur le Mac  ================"
echo "Sur le téléphone : Réglages › Options pour les développeurs › Débogage USB"
echo "(et Débogage sans fil pour le Wi-Fi). Acceptez l'autorisation qui s'affiche."
echo
echo "Connexion :"
echo "  1) Câble USB"
echo "  2) Wi-Fi — première fois (association avec un code, Android 11+)"
echo "  3) Wi-Fi — déjà associé"
read -r -p "Choix [1] : " C; C=${C:-1}

case "$C" in
  2) echo "Sur le téléphone : Débogage sans fil › Associer l'appareil avec un code d'association"
     read -r -p "Adresse IP et port d'association (ex. 192.168.1.30:37123) : " PAIR
     read -r -p "Code d'association : " CODE
     "$ADB" pair "$PAIR" "$CODE" || { read -r; exit 1; }
     echo "Sur l'écran « Débogage sans fil », notez « Adresse IP et port » (port différent)."
     read -r -p "Adresse IP et port de connexion : " CON
     "$ADB" connect "$CON"; echo "$CON" > .omni_wifi ;;
  3) LASTCON=$(cat .omni_wifi 2>/dev/null)
     read -r -p "Adresse IP et port [$LASTCON] : " CON; CON=${CON:-$LASTCON}
     "$ADB" connect "$CON"; echo "$CON" > .omni_wifi ;;
  *) "$ADB" wait-for-usb-device ;;
esac

SERIAL=$("$ADB" devices | awk 'NR>1 && $2=="device"{print $1}' | tail -1)
[ -z "$SERIAL" ] && { echo "Aucun téléphone autorisé. Acceptez l'autorisation sur le téléphone puis relancez."; read -r; exit 1; }
SDK=$("$ADB" -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r')
PKG=$("$ADB" -s "$SERIAL" shell pm list packages | grep -oE 'com\.zhiliaoapp\.musically(\.go)?|com\.ss\.android\.ugc\.trill' | head -1)
echo "Téléphone : $SERIAL (Android SDK $SDK) — TikTok : ${PKG:-introuvable}"
echo
echo "Mode :"
echo "  1) TikTok sur un écran virtuel (recommandé) : vous gérez le live sur le Mac,"
echo "     l'écran du téléphone reste sur Omni Live (le jeu) pour les spectateurs"
echo "  2) Miroir de l'écran du téléphone (contrôle complet)"
echo "  3) Ouvrir Omni Live sur le téléphone"
read -r -p "Choix [1] : " M; M=${M:-1}

COMMON=(-s "$SERIAL" --no-audio --window-title "TikTok LIVE — Omni")
case "$M" in
  1) if [ "${SDK:-0}" -lt 29 ] || [ -z "$PKG" ]; then
       echo "Écran virtuel indisponible (Android 10+ et TikTok requis) : passage en miroir."
       scrcpy "${COMMON[@]}"
     else
       scrcpy "${COMMON[@]}" --new-display=1080x1920/420 --start-app="$PKG" --no-vd-destroy-content || {
         echo "Échec de l'écran virtuel : passage en miroir."; scrcpy "${COMMON[@]}"; }
     fi ;;
  2) scrcpy "${COMMON[@]}" ;;
  3) "$ADB" -s "$SERIAL" shell monkey -p com.elarbi.omnilive -c android.intent.category.LAUNCHER 1 >/dev/null
     echo "Omni Live lancé." ;;
esac
