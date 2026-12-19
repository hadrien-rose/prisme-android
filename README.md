# Prisme (Android)

L'app Prisme d'Hadrien Rose : **la page de Prisme** (`chat.hadrien-rose.com`, protégée par Cloudflare Access) dans une
WebView, telle quelle : le chat, Mails, Pièces, la Dictée, Apprendre. Tout ce qui change dans Prisme arrive dans l'app
sans nouvelle APK ; l'APK n'apporte que ce qu'une WebView ne fait pas seule.

Ce dépôt est public et ne contient **aucun secret** : pas de clé d'API, pas de jeton, pas de clé de signature, pas de
`google-services.json` (ils vivent dans les secrets GitHub et hors dépôt). L'app n'ouvre rien sans le login de son
propriétaire, et aucune donnée de Prisme n'y est gardée en dehors de la WebView.

## Ce que fait l'app

- `MainActivity` : une fenêtre ne va que sur `chat.hadrien-rose.com` et le login Cloudflare Access ; la page ne charge
  que les sites d'Hadrien ; tout autre lien s'ouvre dans le navigateur. Les règles sont dans `Rules`, testées en JVM.
- **Plusieurs fenêtres** : un « nouvel onglet » de Prisme (une pièce, un mail) s'ouvre par-dessus ; Retour le referme.
- **Fichiers et appareil photo** pour les champs de dépôt ; **le micro** de la page (demandé au premier usage).
- **« Partager → Prisme »** depuis une autre app : texte et fichiers rendus à la page par le pont `PrismeNative`, qui en
  fait le même POST que le `share_target` du manifeste (`/partage`, reçu par le service worker).
- **Les téléchargements** (⤓ d'une pièce, un Word, un fichier fabriqué par la page) : dans **Téléchargements**.
- **Les notifications** (`Push`, `WebPush`) : par Firebase, chiffrées pour le téléphone comme les notifications web
  (RFC 8291) ; un toucher ouvre la conversation. Le serveur doit savoir les envoyer : voir `docs/SERVEUR.md`.
- **La mise à jour** (`Updater`, comme Dictée, Apprendre, Notes et Pim) : SHA-256 et signature vérifiés, puis
  l'installeur d'Android demande confirmation. Appui long sur l'icône → « Vérifier les mises à jour ».

## Installer

Télécharger l'APK de la [dernière release](https://github.com/hadrien-rose/prisme-android/releases/latest) sur le
téléphone et l'ouvrir, puis se connecter **par code reçu par e-mail** (Google refuse les connexions depuis une WebView).

## Construire

```
export ANDROID_HOME=~/android-sdk
cp <google-services.json> app/          # hors dépôt ; sans lui, l'app se construit sans notifications
./gradlew test assembleRelease          # clé de débogage sans PRISME_KEYSTORE*, clé de release avec
```

La CI (`.github/workflows/release.yml`) fait la même chose à chaque push sur `main`, après un scan de secrets, et publie
la release que l'app installée propose d'installer. Secrets du dépôt : `KEYSTORE_B64`, `KEYSTORE_PASS`, `KEY_ALIAS`,
`KEY_PASS`, `FIREBASE_JSON_B64`.

**La clé de signature est propre à Prisme** (alias `prisme`) : copie de référence hors dépôt sur le Mac d'Hadrien
(`~/.android-keys/prisme-release.jks` et `prisme-signing.env`). La perdre = plus de mise à jour possible sans réinstaller.
