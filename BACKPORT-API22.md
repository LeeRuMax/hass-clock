# Backport Android 5.1 (API 22)

Ce document décrit les changements apportés à HassClock 0.5.5 (minSdk 26 à l'origine)
pour le faire tourner sous Android 5.1 Lollipop MR1 (API 22).

> ⚠️ Ce portage a été vérifié par analyse statique : compilation Kotlin des sources
> non-Compose et contrôle de toutes les références bytecode contre `android.jar` API 22.
> Il **n'a pas encore été compilé avec Gradle ni testé sur un appareil Android 5.1**.
> Voir « Validation » plus bas avant toute diffusion.

## Build

| Élément | Avant | Après |
|---|---|---|
| `minSdk` | 26 | **22** |
| `versionName` | 0.5.5 | 0.5.5-api22 |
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
  - les racines Let's Encrypt **ISRG Root X1/X2** sont embarquées (`res/raw/`) et
    ajoutées au magasin système sous API 25. Sans elles, toute URL HTTPS signée par
    Let's Encrypt (Nabu Casa, DuckDNS, la plupart des reverse proxies) échoue sous Android 5 ;
  - TLS 1.2 est forcé sur chaque socket ;
  - les WebSockets (`HaButtonListener`, `HaRegistrySync`) envoient désormais le SNI et
    vérifient le nom d'hôte (l'ancienne méthode `createSocket()` + `connect()` ne le
    faisait pas).
- **Démarrage lent des flux radio** : sous Android 5–6, `MediaPlayer` remplit une plus
  grande mémoire tampon avant d'être prêt (environ 5 à 10 s). Les minuteries partaient de la
  demande de préparation et coupaient la lecture dès son démarrage (constaté sur
  l'aperçu en API 22 : `start` immédiatement suivi de `stop`/`reset`). Corrections :
  - aperçu : la durée d'aperçu démarre au début réel de la lecture, avec un plafond
    de 20 s pour la préparation ;
  - alarme : sous API 24, un flux encore en préparation au bout de 8 s obtient
    12 s de plus avant la sonnerie de secours. Une erreur du lecteur déclenche
    toujours la sonnerie de secours immédiatement.
- Paramètres / Coucher : la ligne « Accès Ne pas déranger » est masquée sous API 23
  (elle ne peut pas être accordée).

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
- **Radio / flux HTTPS lus par `MediaPlayer`** : le lecteur multimédia utilise la pile
  TLS du système et ne bénéficie pas des racines Let's Encrypt embarquées. Un flux
  servi uniquement en HTTPS Let's Encrypt peut échouer et basculer sur la sonnerie
  de secours (non observé à ce jour).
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
   - radio : aperçu (5 s audibles) et vraie alarme écran éteint ; URL de flux invalide
     (la sonnerie de secours doit prendre le relais) ;
   - bouton physique HA (WebSocket) en `ws://` et `wss://` ;
   - lumière de réveil et pré-alarme ;
   - ajout de chacun des 8 widgets.
3. Lancer `./gradlew lintDebug` et vérifier qu'aucune erreur `NewApi` n'apparaît.
