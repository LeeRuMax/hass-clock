# Publier une release signée (fork avec backport API 22)

Le workflow `.github/workflows/release.yml` compile, signe et publie l'APK
automatiquement dès qu'un tag `v…` est poussé. La mise en place se fait une seule fois
(étapes 1 à 3), puis chaque publication se limite à l'étape 4.

## 1. Créer la clé de signature (une seule fois)

Il faut le JDK 17 (`keytool`). L'alias **doit** être `hassclock` (imposé par
`app/build.gradle.kts`), et le mot de passe du keystore sert aussi pour la clé.

```bash
keytool -genkeypair -v -keystore release.keystore -alias hassclock \
  -keyalg RSA -keysize 4096 -validity 10000
```

> ⚠️ **Conserve `release.keystore` et son mot de passe en lieu sûr, hors du dépôt.**
> Si tu les perds, tu ne pourras plus publier de mise à jour installable par-dessus
> l'ancienne version : les utilisateurs devront désinstaller l'application et perdront
> leurs réglages. Ne commite jamais ces fichiers.

## 2. Encoder la clé en base64

- Linux : `base64 -w0 release.keystore > keystore.b64`
- macOS : `base64 -i release.keystore -o keystore.b64`
- Windows (PowerShell) :
  `[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.keystore")) | Out-File -NoNewline keystore.b64`

Supprime `keystore.b64` une fois l'étape 3 terminée.

## 3. Déclarer les secrets et activer Actions sur le fork

1. Sur GitHub, dans ton fork : **Settings → Secrets and variables → Actions →
   New repository secret**, puis crée :
   - `HASSCLOCK_KEYSTORE_BASE64` : le contenu de `keystore.b64` ;
   - `HASSCLOCK_KEYSTORE_PASSWORD` : le mot de passe choisi à l'étape 1.
2. Onglet **Actions** du fork : sur un fork, les workflows sont désactivés par défaut.
   Clique sur « I understand my workflows, go ahead and enable them ».

## 4. Publier une version

Mets à jour `versionCode` (+1 à chaque publication) et `versionName` dans
`app/build.gradle.kts`, commite, puis :

```bash
git tag v0.8.1-api22
git push origin v0.8.1-api22
```

Suis l'exécution dans l'onglet **Actions**. En 5 à 10 minutes, la release apparaît dans
**Releases** avec `hass-clock-v0.8.1-api22.apk` et son empreinte `.sha256`.

Variante sans ligne de commande : **Releases → Draft a new release → Choose a tag**,
tape un nouveau tag (`v0.8.1-api22`), puis **Publish release**. Le workflow joint
l'APK à cette release quelques minutes plus tard.

## En cas d'échec

- *Secrets … must be set* : l'étape 3 n'est pas faite, ou un nom de secret est mal orthographié.
- *Keystore was tampered with, or password was incorrect* : mauvais mot de passe, ou
  base64 corrompu (retours à la ligne en trop). Refais l'étape 2.
- *No key with alias 'hassclock'* : la clé n'a pas été créée avec `-alias hassclock`.
- *APK is signed with the debug key* : la signature n'a pas été prise en compte. Le
  workflow refuse alors de publier, volontairement.

## À savoir

- L'APK est signé avec **ta** clé, pas celle de l'auteur d'origine : il ne s'installe
  pas par-dessus la version officielle de HassClock (désinstallation nécessaire).
- Obtainium : ajoute l'URL de **ton** fork pour recevoir les mises à jour.
- Le workflow `build.yml` (APK debug dans *Artifacts*) continue de tourner à chaque push.
