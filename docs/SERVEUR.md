# Ce que l'app attend du serveur Prisme : les notifications par Firebase

L'app Prisme reçoit les mêmes notifications que la page installée par Chrome (`prisme/push.py` : un tour Dev parti en
Bypass qui finit, questionne ou échoue, la fin d'une Nuit), mais par **Firebase Cloud Messaging** : une WebView n'a pas
de Web Push. Le contenu reste **chiffré pour le téléphone** (RFC 8291, la fonction `chiffrer` actuelle) ; Firebase ne
transporte qu'un bloc illisible.

## Le contrat

1. **L'abonnement** passe par la porte existante, `POST /api/push/abonnement`, avec la session Access de la WebView :

   ```json
   {"endpoint": "fcm:<jeton Firebase>", "keys": {"p256dh": "<65 octets b64url>", "auth": "<16 octets b64url>"},
    "appareil": "App Prisme · Pixel 11"}
   ```

   Le jeton suit `^[A-Za-z0-9_:.-]{20,4096}$`. `endpoint_ok` doit accepter ce préfixe `fcm:` (en plus des services
   web connus). L'app se réabonne à chaque ouverture (UPSERT, comme aujourd'hui) et quand Firebase change son jeton.

2. **L'envoi** : dans `push_envoyer`, un endpoint `fcm:<jeton>` part par l'API FCM HTTP v1, jamais en Web Push.

   ```
   POST https://fcm.googleapis.com/v1/projects/<project_id>/messages:send
   Authorization: Bearer <jeton OAuth2 du compte de service, portée https://www.googleapis.com/auth/firebase.messaging>
   {"message": {"token": "<jeton>",
                "data": {"c": "<b64url(chiffrer(json, p256dh, auth))>"},
                "android": {"priority": "high", "ttl": "<PUSH_TTL>s", "collapse_key": "<cid sans tirets, 32 car.>"}}}
   ```

   - `json` = le même `{titre, texte, tag, cid}` qu'aujourd'hui. **Le corps entier d'un message FCM fait 4 096 octets au
     plus** : le JSON en clair doit rester sous ~2 400 octets avant chiffrement et base64url (`PUSH_MAX` est à 3 000 pour
     le Web Push : il faut un plafond propre à FCM).
   - Un message **data seulement** (pas de bloc `notification`) : c'est l'app qui déchiffre et affiche.
   - Le jeton OAuth2 : une assertion JWT RS256 signée avec la clé du compte de service (`cryptography` est déjà là),
     échangée sur `https://oauth2.googleapis.com/token` (`grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer`),
     gardée en mémoire jusqu'à ~5 min avant son expiration (1 h).
   - Réponse 404, ou 400 avec `UNREGISTERED` / `INVALID_ARGUMENT` sur le jeton → l'abonnement est retiré (comme les
     404 / 410 du Web Push). Les autres échecs comptent dans `echecs` / `last_err`, comme aujourd'hui.
   - Les deux appels passent par `prisme/sortant.py::appel` et entrent au registre `contrats/dependances.json`
     (`fcm` et `google-oauth`) ; un serveur d'essai ne les fait pas (`essai.refus("push")`).

3. **La clé du compte de service** (le JSON téléchargé dans la console Firebase : Paramètres du projet → Comptes de
   service → Générer une nouvelle clé privée) vit dans `data/secrets/fcm-service-account.json`, droits 600, jamais dans
   le dépôt ni un journal. `project_id` se lit dans ce fichier. Absent = les abonnements `fcm:` restent, rien ne part,
   et `push_disponible()` le dit pour eux.

## Ce que l'app fait de son côté (dépôt `prisme-android`)

- `Push.kt` : la paire de clés du téléphone, l'abonnement, l'affichage ; `WebPush.kt` : le déchiffrement (testé sur le
  vecteur de la RFC 8291, `RulesTest.webPushRfc8291`).
- Un toucher ouvre `/?conv=<cid>` (le `cid` doit être un uuid, sinon l'accueil).
