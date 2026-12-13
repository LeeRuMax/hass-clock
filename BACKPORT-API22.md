# Backport Android 5.1 (API 22)

Ce document décrit les changements apportés à HassClock 0.8.1 (minSdk 26 à l'origine ; backport
initialement fait sur la 0.5.5, puis rebasé)
pour le faire tourner sous Android 5.1 Lollipop MR1 (API 22).

> ⚠️ Ce portage a été vérifié par analyse statique : compilation Kotlin des sources
> non-Compose et contrôle de toutes les références bytecode contre `android.jar` API 22.
> Il **n'a pas encore été compilé avec Gradle ni testé sur un appareil Android 5.1**.
> Voir « Validation » plus bas avant toute diffusion.

## Build

| Élément | Avant | Après |
|---|---|---|
| `minSdk` | 26 | **22** |
| `versionName` | 0.8.1 | 0.8.1-api22 |
| `java.time` | natif (API 26+) | **core library desugaring** (`desugar_jdk_libs` 2.1.4) |
| Icône | adaptive-icon uniquement (`mipmap-anydpi-v26`) | + PNG `mipmap-{m,h,xh,xxh,xxxh}dpi/ic_launcher.png` |

Compose (BOM 2024.12.01) et `activity-compose` 1.9.3 supportent l'API 21 : aucune
montée ou descente de version de bibliothèque n'est nécessaire.

## Code

Tous les appels à des API > 22 passent désormais par `compat/Compat.kt` :

| API d'origine | Niveau | Remplacement sous API 26 |
|---|---|---|
| `NotificationChannel` / `createNotificationChannel` | 26 | ignoré (`Compat.createChannel`) |
| `Notification.Builder(ctx, channelId)` | 26 | `Notification.Builder(ctx)` + priorité émulée depuis l'importance du canal |
| `Notification.Action.Builder(Icon?, …)` | 23 | surcharge `int` (API 20) |
| `startForegroundService` | 26 | `startService` |
| `stopForeground(STOP_FOREGROUND_REMOVE)` | 24 | `stopForeground(true)` |
| `setExactAndAllowWhileIdle` / `setAndAllowWhileIdle` | 23 | `setExact` / `set` (pas de Doze en API 22) |
| `VibrationEffect` | 26 | `vibrate(long[], repeat)` |
| `isNotificationPolicyAccessGranted`, `setInterruptionFilter` | 23 | considéré « non accordé » |
| `Notification.Builder.setTimeoutAfter` | 26 | omis |
| `java.util.Base64` | 26 | `android.util.Base64` |
| `setShowWhenLocked` / `setTurnScreenOn` | 27 | `FLAG_SHOW_WHEN_LOCKED` / `FLAG_TURN_SCREEN_ON` sous API 27 |

Autres ajouts :

- **Wake lock au déclenchement de l'alarme** (`Compat.startWakefulService`) : sans
  `startForegroundService`, le CPU pouvait se rendormir entre le `BroadcastReceiver`
  et le service.
- **TLS** (`compat/Tls.kt`, installé par la nouvelle classe `HassClockApplication`) :
  - les racines Let's Encrypt **ISRG Root X1/X2** sont embarquées (`res/raw/`). Au
    démarrage, l'application regarde le magasin de certificats du système et n'active le
    module que s'il manque l'une des deux : X1 est absente avant Android 7.1.1, X2 avant
    Android 14. Sans X2, les chaînes ECDSA de Let's Encrypt (E5–E9 et, depuis 2026, la
    hiérarchie « Generation Y » YE1–YE3 → Root YE → X2) échouent quand le serveur
    n'envoie pas le cross-sign X2-par-X1. Constaté sous Android 7.1.1 (API 25) : échec
    des requêtes RadioBrowser, donc « stream unavailable » et sonnerie par défaut ;
  - TLS 1.2 est forcé sur chaque socket ;
  - les WebSockets (`HaButtonListener`, `HaRegistrySync`) envoient désormais le SNI et
    vérifient le nom d'hôte (l'ancienne méthode `createSocket()` + `connect()` ne le
    faisait pas).
- **Lecture radio / streaming sous API 24** (`compat/LegacyStreamPlayer.kt`).
  Diagnostic sur émulateur API 22 : la piste audio est créée sur `STREAM_ALARM` avec un
  volume correct, mais elle reste en état « filling » (aucune donnée décodée). Les logs
  montrent `IMediaHTTPConnection: requested 21632, got 4294967295` puis
  `NuCachedSource2: caching reached eos`. La couche HTTP interne de `MediaPlayer` échoue
  en se reconnectant au flux à une position donnée (requête `Range`), ce qu'un flux radio
  en direct ne gère pas. NuPlayer traite ensuite l'échec comme une fin de flux, sans
  erreur : l'alarme ou l'aperçu restent silencieux et la sonnerie de secours ne se
  déclenche pas. Android 7 n'a pas ce problème.
  Sous API 24, les flux passent donc par **Media3 ExoPlayer + OkHttp** (qui réutilise
  le magasin TLS de `Tls.kt` et gère aussi `ICY 200 OK` et les redirections
  http↔https), avec un délai de 15 s avant la sonnerie de secours. Une erreur
  de lecture déclenche la sonnerie de secours immédiatement. À partir de l'API 24, le
  `MediaPlayer` d'origine reste utilisé.
  Dépendances ajoutées : `media3-exoplayer`, `media3-exoplayer-hls`,
  `media3-datasource-okhttp` 1.5.1, `okhttp` 4.12.0 (environ 2 Mo sur l'APK).
  En cas d'échec, l'erreur est journalisée : `adb logcat -s HassClockStream`.
- **Diagnostic** : les échecs de recherche d'URL RadioBrowser étaient ignorés sans
  trace ; ils sont maintenant journalisés (`adb logcat -s HassClockStream`).
- **Aperçu radio** : la durée d'aperçu (5 s) démarre au début réel de la lecture, avec un
  plafond de 20 s pour la préparation. Auparavant elle partait de la demande de
  lecture et coupait l'aperçu dès son démarrage sur les appareils lents.
- **Langue de l'application** (`util/LocaleHelper.kt`, ajouté en 0.6.0) :
  `Configuration.getLocales()` / `setLocales()` (API 24) ne sont appelés qu'à partir de
  l'API 24. En dessous, on utilise `Configuration.locale` / `setLocale()`. Sans ce garde-fou,
  l'application plantait (`NoSuchMethodError`) dès le formatage d'une date ou le choix d'une
  langue. Sous l'API 33, le choix de langue passe par les préférences internes et
  la recréation de l'activité, comme sur Android 8–12 dans la version d'origine.
- Paramètres / Coucher : la ligne « Accès Ne pas déranger » est masquée sous API 23
  (elle ne peut pas être accordée).

## Fonctionnalités ajoutées dans ce fork

Ces changements ne sont pas liés à l'API 22 : ils s'appliquent à toutes les versions d'Android.

- **Plus de bandeau pendant la sonnerie** : tant que l'écran de sonnerie n'est pas affiché,
  la notification reste prioritaire avec « intent plein écran » (c'est elle qui allume l'écran
  et affiche l'alarme). Dès que l'écran de sonnerie est visible, il prévient le service
  (`ACTION_RINGING_SHOWN`), qui republie la même notification sur un canal discret
  (« Alarme en cours », importance basse, sans plein écran). Le bandeau disparaît. Android
  impose de garder une notification pour un service au premier plan : elle reste
  dans le volet, avec ses boutons Arrêter et Répéter.
- **Écran de sonnerie de type lecteur** (`AlarmRingingActivity`,
  `ui/screens/AlarmRingingComponents.kt`, paquet `media/`) :
  - l'heure affichée est l'**heure courante**, mise à jour chaque seconde, et non plus
    l'heure de déclenchement ;
  - une carte lecteur affiche pochette, titre, artiste, album ou station, et la sortie
    audio. Sources :
    - titre / artiste des radios, dans l'ordre : métadonnées ICY (MP3/AAC) ; commentaires
      Vorbis transmis dans le flux pour l'Ogg (Vorbis, Opus, FLAC) et le FLAC natif,
      qu'Icecast n'envoie pas en ICY (c'est ce que lit ffmpeg, donc Music Assistant) ; page
      d'état Icecast `/status-json.xsl` du même serveur ;
    - radio sur le téléphone : nom et logo de la station (RadioBrowser ; logos SVG rendus
      avec AndroidSVG, affichés en entier plutôt que recadrés), puis le titre en
      cours lu dans les métadonnées ICY (Shoutcast/Icecast) toutes les 20 s, si la radio les
      diffuse (pas de métadonnées ICY pour les flux HLS) ;
    - **pochette du titre en cours via Music Assistant** (radio sur le téléphone et
      haut-parleur HA) : à chaque nouveau morceau (artiste + titre), l'application lance
      `music_assistant.search` via HA (filtre `artist`, puis recherche texte pour les anciennes
      versions de MA), garde le morceau dont le titre et l'artiste correspondent, et télécharge
      son image en HTTP : CDN du fournisseur, ou image proxy de MA. Si l'URL de l'image proxy
      pointe vers une adresse interne de l'add-on, la même URL est réessayée sur l'hôte de HA.
      Sans résultat, on garde l'image précédente (logo de la station, image de l'entité). Le
      cache est fait par morceau. La recherche de pochette « radio » propre à MA (bibliothèque
      puis MusicBrainz) ne tourne que quand MA lit lui-même le flux et n'est pas exposée par
      son API, d'où cette approche ;
    - haut-parleur HA / Music Assistant : attributs `media_title`, `media_artist`,
      `media_album_name` et `entity_picture` de l'entité `media_player`, lus toutes les 5 s.
      Le jeton HA n'est envoyé qu'au serveur HA lui-même, jamais à un hébergeur de pochettes tiers ;
    - Spotify : `GET /v1/me/player/currently-playing` toutes les 5 s ;
    - sonnerie locale : nom de la sonnerie, icône à la place de la pochette ;
  - **portrait** : heure en haut, pochette au centre (taille adaptée à l'espace libre,
    masquée sur les très petits écrans), boutons en bas. **Paysage** : deux bandes de
    hauteur 1:3. En haut, l'heure et la date côte à côte (sans le libellé de l'alarme,
    taille des chiffres calculée sur la hauteur de la bande), puis Arrêter et Répéter.
    En mode NFC : l'indication NFC et le bouton d'appui long de secours. En bas, le
    lecteur : pochette aussi haute que la bande (40 % de la largeur au plus), textes à droite.
    Le contenu évite les encoches (`safeDrawingPadding`).
- **Liste d'alarmes unifiée** : l'alarme de réveil du mode Coucher n'est plus mise à part.
  Les en-têtes « Réveil » et « Alarmes » ont disparu, et toutes les alarmes sont triées par
  heure, y compris dans le stockage (`ClockStore`). Activer ou désactiver cette alarme depuis
  la liste met toujours à jour l'écran Coucher.
- **Mode compact de la liste d'alarmes** : un bouton en haut de l'écran Alarmes bascule
  entre cartes détaillées et une ligne par alarme (heure, jours, libellé, indicateurs
  haut-parleur / lumière / NFC, interrupteur), d'environ 56 dp au lieu de 130 dp. Si la
  source est Music Assistant ou Spotify, le même badge média que dans la vue détaillée
  (icône radio / musique et titre, en bleu HA ou vert Spotify) s'affiche sur la ligne. Il
  partage la largeur avec les jours et le libellé, chacun tronqué si nécessaire. Le choix est
  mémorisé (`AppSettings.compactAlarmList`). En mode compact, « passer la prochaine » se fait
  depuis la vue détaillée ; une alarme déjà passée affiche une icône ambre pour la rétablir.

### Requêtes vers des services tiers

`util/AppUserAgent.kt` : RadioBrowser, métadonnées ICY et pochettes utilisent le
User-Agent `HassClock/<version> (+https://github.com/lamauny/hass-clock) Android/<version>`.
Wikimedia (qui héberge beaucoup de logos de stations) répond HTTP 429 aux clients qui ne
s'identifient pas avec un nom et une URL ou un e-mail de contact.

## Limitations connues sous Android 5.1

- **Ne pas déranger** : aucune API ne permet à une application de piloter le mode
  « Interruptions ». Les options « Couper Ne pas déranger à l'alarme » et
  « Ne pas déranger » du mode Coucher n'ont donc pas d'effet. Les actions Home Assistant du
  mode Coucher fonctionnent normalement.
- **Effets du mode Coucher** (gris, mode sombre, fond d'écran atténué…) : réservés à
  Android 15+, comme dans la version d'origine.
- **Widgets** : pas d'aperçu riche (`previewLayout` est réservé à l'API 31) ; les cadrans
  analogiques n'ont pas d'aiguille des secondes et le double cadran affiche l'heure
  locale, comme sur Android 8–11 dans la version d'origine. Les widgets sur l'écran
  de verrouillage n'existent plus depuis Android 5.
- **Titres Music Assistant sur le haut-parleur du téléphone** : comme dans la version
  d'origine (toutes versions d'Android), le téléphone ne sait lire que les radios
  (via RadioBrowser) ou les URL http(s) directes. Un titre, album ou playlist Music
  Assistant n'est lisible sur le téléphone que via Spotify connecté. Sinon :
  « stream unavailable » et sonnerie par défaut. Sur un haut-parleur Home Assistant, c'est
  HA/Music Assistant qui lit le titre.
- **TLS 1.3** n'est pas disponible sous Android 5 (TLS 1.2 suffit pour Home Assistant).

## Validation

1. Compiler : `./gradlew testDebugUnitTest assembleDebug` (ou pousser la branche :
   le workflow GitHub Actions existant produit l'APK `hass-clock-debug-apk`).
2. Tests sur un appareil ou émulateur **API 22** :
   - alarme écran éteint et verrouillé (affichage par-dessus l'écran de verrouillage, son,
     vibration, Snooze / Stop depuis la notification) ;
   - alarme après redémarrage du téléphone ;
   - minuteur en arrière-plan, notification « +1 min » ;
   - connexion HA en HTTP local **et** en HTTPS Let's Encrypt / Nabu Casa ;
   - radio en alarme (écran éteint) et en aperçu (environ 5 s audibles) : un flux MP3 HTTP,
     un flux HTTPS, un flux AAC ou HLS, et une URL invalide (la sonnerie de secours doit
     prendre le relais) ;
   - bouton physique HA (WebSocket) en `ws://` et `wss://` ;
   - lumière de réveil et pré-alarme ;
   - ajout de chacun des 8 widgets ;
   - sélecteur de langue (Système, English, Nederlands, Deutsch, Français, Español) :
     textes de l'application, notifications et widgets ;
   - pré-alarme avec réveil Wi-Fi / HA (`NetworkWakeHelper`, ajouté en 0.8.1) ;
   - écran de sonnerie en **portrait et en paysage** (rotation pendant la sonnerie), avec :
     radio sur le téléphone (logo + titre en cours), haut-parleur HA / Music Assistant,
     Spotify, sonnerie locale, alarme NFC (appui long de secours), téléphone verrouillé ;
   - absence de bandeau une fois l'écran de sonnerie affiché, alarme écran éteint et allumé ;
   - mode compact : bascule, interrupteurs, ouverture de l'éditeur, alarme « passée »,
     persistance après redémarrage de l'app.
3. Lancer `./gradlew lintDebug` et vérifier qu'aucune erreur `NewApi` n'apparaît.
