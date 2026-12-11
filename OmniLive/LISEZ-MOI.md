# Omni Live — jouer sur Mac, diffuser en LIVE TikTok depuis Android

Omni Live relie trois éléments open source :

- **OBS Studio** sur le Mac. Il compose l'image : jeu, webcam, son, scènes et habillage.
- **L'APK Omni Live** sur Android. Elle affiche l'image d'OBS en plein écran, pilote OBS à distance et sert l'habillage animé.
- **scrcpy** sur le Mac. Il affiche la fenêtre TikTok LIVE du téléphone sur le Mac, pour gérer les commentaires, les cadeaux et l'arrêt du live.

```
 Mac : jeu ─► OBS ──(SRT, Wi-Fi)──► Android : Omni Live (plein écran) ──► TikTok « Jeu mobile »
            ▲  ▲                         │
            │  └──── pilotage (WebSocket)┘   ◄── habillage animé servi par le téléphone
            └── scrcpy : fenêtre TikTok LIVE du téléphone affichée sur le Mac
```

---

## 0. Avec l'app Mac Omni Studio (sans OBS)

Si tu utilises **Omni Studio** (dossier `OmniStudio`), il n'y a rien à régler dans OBS. Dans Omni Live, va dans *Réglages › Scanner le QR d'Omni Studio*, puis scanne le QR code de l'onglet *Appairage* du Mac.

Le téléphone retrouve ensuite le Mac automatiquement. Tout le panneau de l'app pilote Omni Studio comme il piloterait OBS. Les sections ci-dessous concernent l'utilisation avec OBS.

## 1. Réglages d'OBS sur le Mac (une seule fois)

1. **Serveur WebSocket.** Ouvrez *Outils › Paramètres du serveur WebSocket* :
   - cochez *Activer le serveur WebSocket* (port **4455**) ;
   - cliquez sur *Afficher les infos de connexion* et notez le **mot de passe**.
2. **Sortie vers le téléphone.** Ouvrez *Paramètres › Stream* :
   - Service : **Personnalisé** ;
   - Serveur : `srt://0.0.0.0:9000?mode=listener` ;
   - Clé : laissez le champ vide.
3. **Encodeur.** Ouvrez *Paramètres › Sortie* :
   - encodeur **Apple VT H264 (matériel)** ;
   - débit entre 4 000 et 6 000 kbps.
4. **Format de l'image.** Ouvrez *Paramètres › Vidéo* :
   - pour un live vertical : **1080×1920** ;
   - pour un live horizontal : 1920×1080 (téléphone tenu à l'horizontale).
5. **Sources.** Créez au moins une scène avec ces sources :
   - *Capture d'écran macOS* : le jeu ;
   - *Périphérique de capture vidéo* : la webcam ;
   - *Capture d'entrée audio* : le micro du Mac ;
   - l'audio de l'application ou du bureau, pour le son du jeu.

   Dupliquez ensuite la scène autant de fois que vous voulez (« Jeu », « Discussion », « Pause »…).
6. **Pare-feu.** Si macOS bloque la connexion, autorisez OBS dans *Réglages Système › Réseau › Coupe-feu*.

## 2. Omni Live sur Android

1. Installez `OmniLive.apk`. Si Android le demande, autorisez l'installation d'applications de cette source.
2. Au premier lancement, remplissez :
   - l'**adresse IP du Mac**, que vous trouvez dans *Réglages Système › Wi-Fi › Détails* ;
   - le mot de passe WebSocket noté plus haut.
3. Dans OBS, cliquez sur **Démarrer le streaming**. L'image d'OBS apparaît sur le téléphone.
4. **Appui long sur l'écran** : le panneau de contrôle s'ouvre. Il se referme seul après 12 s sans toucher, ou d'un simple appui.
   Pendant qu'il est ouvert, les spectateurs le voient : ouvrez-le brièvement, ou pilotez plutôt depuis le Mac.

### Ce qui se pilote depuis le téléphone

| Section | Fonctions |
|---|---|
| Affichage | Plein écran avec ou sans rognage, relance du flux |
| Sortie OBS | Démarrer ou arrêter l'envoi vers le téléphone |
| Scènes | Changer de scène, avec transition animée |
| Transitions | Transition OBS (fondu, glissement, balayage, stinger…) et sa durée ; transitions animées Omni : balayage, rideau, logo, flash, glitch |
| Sets et habillage | 8 plateaux animés (journal TV, talk-show, podcast, gaming, sport, culture, minimaliste, fête) ; vos décors importés (Canva, graphiste) ; 7 jeux de couleurs ; 6 dispositions (plein jeu, jeu + caméra, présentateur, écran géant, duo, pause) avec cadres lumineux ; logo, « EN DIRECT », horloge, bannière, titre d'émission, nom et fonction de l'invité, titre d'info et **⚡ FLASH INFO**, bandeau défilant, appel à l'action, compte à rebours, écran de pause |
| Sources de la scène | Afficher ou masquer chaque source (webcam, jeu…) |
| Audio du Mac | Couper le son et régler le volume de chaque source (micro, jeu, bureau) |
| Réglages webcam du Mac | Tous les paramètres de la source (appareil, résolution, cadence…) ; couleurs (luminosité, contraste, saturation, gamma, teinte) ; fond vert ; netteté ; placement (plein écran, coins, moitiés) ; miroir ; rotation ; recadrage ; ouverture des propriétés et des filtres dans OBS |
| Caméra du téléphone | Bulle déplaçable de 3 tailles, caméra avant ou arrière ; zoom, exposition, ISO et obturation manuels, anti-scintillement 50 Hz, lampe, mise au point manuelle, balance des blancs, effets, stabilisation, réduction du bruit, netteté, miroir |

**Émissions personnalisables.** En haut de *Sets et habillage*, chaque émission enregistrée garde :

- son **nom** (affiché en logo), le **titre de l'épisode** et son étiquette ;
- ses **présentateurs et invités** : nom et fonction, modifiables à tout moment ;
- ses **titres et rubriques** prêts à afficher ;
- son bandeau défilant, son décor et ses couleurs.

Tu peux créer, dupliquer ou supprimer une émission. **Afficher** sur une personne fait apparaître son nom à l'écran avec l'animation. Un titre s'envoie en un appui en *Titre d'info* (avec effet flash) ou en *Bannière*. Si tu modifies un texte déjà affiché, il change aussitôt à l'écran. Un texte est enregistré quand tu valides le clavier ou que tu passes à un autre champ.

**Installer l'habillage.** Dans *Sets et habillage*, appuyez sur **« Installer l'habillage dans la scène active »**. L'app ajoute deux sources navigateur dans OBS :

- *Omni Décor*, placée tout en bas ;
- *Omni Habillage*, placée tout en haut.

Refaites cette opération dans chaque scène où vous voulez l'habillage. Le téléphone sert cette page à OBS sur le port **8765**, et l'app met l'adresse à jour toute seule si l'IP du téléphone change.

**Décors Canva.** Créez une image en 1920×1080 (ou 1080×1920 pour un live vertical) et téléchargez-la sur le téléphone. Ensuite, *Sets › Importer un décor*. Pour qu'une personne apparaisse dans le décor, utilisez un fond vert derrière elle et activez *Fond vert* dans *Réglages webcam du Mac*.

## 3. Lancer le LIVE TikTok

1. Dans TikTok, ouvrez **+ › LIVE › Jeu mobile**, donnez un titre et lancez le live.
2. Revenez dans **Omni Live**. TikTok diffuse l'écran du téléphone.
3. Activez *Ne pas déranger* pour qu'aucune notification n'apparaisse en direct.
4. Le **micro du téléphone** se règle dans le panneau du LIVE TikTok.

## 4. Gérer la fenêtre TikTok LIVE depuis le Mac

Double-cliquez sur `mac/Gerer TikTok Live depuis le Mac.command`. Au premier lancement, le script télécharge scrcpy.

- **Connexion** au choix :
  - par **câble USB** : activez *Débogage USB* ;
  - par **Wi-Fi** : activez *Débogage sans fil*, sur Android 11 ou plus récent.
- **Mode 1, recommandé.** TikTok s'ouvre sur un **écran virtuel** affiché sur le Mac. Vous y gérez le live (commentaires, cadeaux, arrêt), pendant que l'écran du téléphone reste sur Omni Live pour les spectateurs. Il faut Android 10 ou plus récent. Ce mode reste à tester avec votre téléphone : si TikTok refuse de tourner sur l'écran virtuel, le script passe tout seul en miroir.
- **Mode 2.** Miroir complet de l'écran du téléphone, contrôlé au clavier et à la souris.

## 5. Compiler l'APK soi-même

Il y a deux façons :

- avec **Android Studio** : ouvrez ce dossier, puis *Build › Build APK* ;
- sans Android Studio : double-cliquez sur `mac/Compiler l'APK sur le Mac.command`. Il télécharge le JDK, le SDK Android et Gradle (environ 1,5 Go), puis dépose les APK dans `APK/`.

## Omni Scripts : automatiser les animations (inspiré de vMix)

Dans *Sets et habillage › Omni Scripts*, chaque script est une liste d'actions, une par ligne. On le lance d'un appui, ou automatiquement grâce à un **déclencheur** :

- seulement avec le bouton ;
- à l'entrée dans une scène ;
- au début de la sortie OBS ;
- toutes les N minutes ;
- à la fin du compte à rebours.

| Action | Effet |
|---|---|
| `scene "Jeu + caméra"` | change de scène, avec la transition Omni |
| `disposition duo` | `plein-jeu`, `jeu-camera`, `presentateur`, `ecran-geant`, `duo`, `pause` |
| `transition rideau` | `balayage`, `rideau`, `logo`, `flash`, `glitch` |
| `nom 1` ou `nom "Nom" "Fonction"` | affiche la personne n°1 de l'émission, ou un nom libre |
| `titre "Texte"` | titre d'info avec effet flash |
| `banniere "Texte"`, `cta "Texte"` | bannière, appel à l'action |
| `bandeau "Info 1 \| Info 2"` | remplit et affiche le bandeau défilant |
| `afficher …` ou `masquer …` | `logo`, `direct`, `horloge`, `banniere`, `titre-emission`, `nom`, `titre`, `bandeau`, `cta`, `compte`, `pause`, `cadres`, `tout` |
| `compte 5` | compte à rebours de 5 minutes |
| `decor talk`, `couleurs bleu` | change le décor ou les couleurs |
| `source "Webcam" off`, `muet "Micro" on`, `volume "Micro" 80` | pilote les sources et le son d'OBS |
| `attendre 8` | pause de 8 secondes |
| `lancer "Autre script"` | lance un autre script |
| `donnees` | recharge la source de données |
| `suivant` | passe au segment suivant du programme |
| `boucle` | recommence le script |

Cinq exemples sont fournis : *Intro de l'émission*, *Rappel abonnement* (toutes les 10 min), *Flash info*, *Pause 5 minutes*, et *Retour de pause* (à la fin du compte à rebours).

**Source de données.** Dans Google Sheets, publiez la feuille en CSV (*Fichier › Partager › Publier sur le web*), puis collez le lien dans l'app. Chaque ligne suit le format `type, texte, texte 2`, avec les types `titre`, `bandeau`, `nom`, `invite`, `banniere` ou `cta`.

**Programme.** Saisissez un segment par ligne, au format `Titre | durée`. Le segment en cours devient le titre de l'émission, et la bannière annonce « À SUIVRE : … ». Le passage au segment suivant est automatique si une durée est indiquée.

## Roblox et jeux protégés par anti-triche

L'anti-triche de Roblox bloque la « Capture de jeu » d'OBS, qui s'injecte dans le jeu : on obtient un écran noir.

La capture d'application de macOS ne touche pas au jeu et fonctionne. Pour l'ajouter :

1. Lancez Roblox sur le Mac.
2. Dans Omni Live, ouvrez *Sets › Disposition › 🎮 Capturer un jeu*.
3. Choisissez **Roblox**. L'app crée deux sources dans OBS :
   - « Roblox (image) » : l'image de Roblox seul, même en plein écran ;
   - « Roblox (son) » : le son de Roblox seul.

   Ces sources deviennent automatiquement la source « jeu » des dispositions.

Si Roblox n'est pas ouvert, l'app capture l'écran entier en attendant : relancez l'assistant une fois le jeu ouvert. Il faut OBS 30+ et macOS 13+.

Sur le téléphone, il n'y a aucune restriction : TikTok filme Omni Live, jamais Roblox directement.

## Dépannage

- **Rien ne s'affiche sur le téléphone.** OBS doit être en « streaming », et le Mac et le téléphone sur le même Wi-Fi. Vérifiez l'IP du Mac et le port 9000.
- **« OBS non connecté ».** Vérifiez que le serveur WebSocket est activé, le port 4455 et le mot de passe.
- **L'image saccade.** Utilisez le Wi-Fi 5 GHz ou l'Ethernet pour le Mac, baissez le débit d'OBS, ou augmentez la mémoire tampon dans les réglages de l'app.
- **L'habillage n'apparaît pas.** Le téléphone doit avoir Omni Live ouvert, car c'est lui qui sert la page. Appuyez à nouveau sur « Installer l'habillage ».

## Logiciels open source utilisés

OBS Studio et obs-websocket (GPL-2.0), libVLC (LGPL-2.1), scrcpy (Apache-2.0), OkHttp (Apache-2.0), AndroidX et CameraX (Apache-2.0).
