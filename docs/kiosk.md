# Mode kiosque et économies d'énergie

## Ce que fait l'app

Quand « Mode kiosque » est activé (Admin › Réglages), l'app :

- verrouille l'écran sur la borne (pas d'accueil, d'applis récentes, de volet de notifications ni de réglages rapides) ;
- coupe ce qui consomme sans servir : Bluetooth, NFC, localisation, synchronisation automatique des comptes, vibrations
  au toucher, partage de connexion (point d'accès Wi-Fi : l'app ne s'en sert pas) ; seul le Wi-Fi reste allumé ;
- retient la valeur d'origine de chaque réglage modifié et la remet en sortant du kiosque.

Le niveau atteint dépend de ce que la tablette autorise. L'écran **Admin › Réglages › Verrouillage du kiosque** affiche
ce qui est réellement en place (✓ / ✗) et quoi faire pour le reste.

| Mesure | Propriétaire de l'appareil | Sans propriétaire |
| --- | --- | --- |
| Accueil, récents, volet, réglages rapides, barre d'état | bloqués | épinglage d'écran (quittable par le geste Android) + barres masquées |
| Bluetooth | coupé (restriction) | à couper à la main |
| NFC, UWB (Android 14+) | coupés (restriction) | à couper à la main |
| Point d'accès Wi-Fi | coupé (restriction) | à couper à la main |
| Localisation | coupée | coupée si WRITE_SECURE_SETTINGS accordé, sinon à la main |
| Synchro automatique | coupée | coupée |
| Vibrations au toucher | coupées si « modifier les paramètres système » accordé | idem |
| Données mobiles | à couper à la main (aucune API) | à la main |
| Écran de verrouillage | désactivé | inchangé |

## Sortir du kiosque (à tester avant chaque événement)

1. Touchez la zone admin cachée et tapez le code PIN admin.
2. Réglages › Verrouillage du kiosque › **Quitter le kiosque et restaurer les réglages**.
3. Pour rendre la tablette normale pour de bon : **Retirer le propriétaire de l'appareil** (après quoi l'app peut être
   désinstallée).

Secours par câble USB, si l'écran est inutilisable :

```sh
adb shell am broadcast -a com.photobooth.KIOSK_EXIT -n com.photobooth/.kiosk.KioskEscapeReceiver
# ou, pour aussi retirer le propriétaire de l'appareil :
adb shell am broadcast -a com.photobooth.KIOSK_EXIT -n com.photobooth/.kiosk.KioskEscapeReceiver --ez removeOwner true
```

## Installer le mode complet (propriétaire de l'appareil)

Android n'accepte un propriétaire que sur une tablette **sans aucun compte** (Google, Samsung…). Ne supprimez pas de
compte pour ça sans être sûr de ce que vous faites : sinon, réinitialisez la tablette et sautez l'ajout de compte.

1. Installez la version **release** (signée avec la clé de `~/.android/photobooth-release.properties`) : un
   propriétaire installé en debug ne pourra plus être mis à jour avec la release (clé différente), il faudrait le retirer
   d'abord.
   ```sh
   ./gradlew :app:assembleRelease
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```
2. Vérifiez qu'aucun compte n'est présent : `adb shell dumpsys account | grep -i "Accounts:"` doit afficher `Accounts: 0`.
3. Rendez l'app propriétaire :
   ```sh
   adb shell dpm set-device-owner com.photobooth/.kiosk.KioskAdminReceiver
   ```
4. Ouvrez l'app, activez le mode kiosque, vérifiez l'écran « Verrouillage du kiosque », puis **testez la sortie**.

## Sans propriétaire (tablette avec comptes)

Accordez ce qu'Android permet par adb (une fois, persiste aux mises à jour) :

```sh
adb shell pm grant com.photobooth android.permission.WRITE_SECURE_SETTINGS   # localisation, notifications flottantes, PIN pour désépingler
adb shell appops set com.photobooth WRITE_SETTINGS allow                       # vibrations au toucher
adb shell svc nfc disable                                                      # NFC (l'app ne peut pas le faire elle-même)
adb shell svc bluetooth disable                                                # Bluetooth
```

Puis, à la main : Réglages › Connexions › couper Bluetooth, NFC, point d'accès mobile et données mobiles ;
Réglages › Écran : luminosité automatique activée. Activez « Épinglage d'application » (Sécurité) si Android le demande.

## Économies d'énergie

- Le flux de l'appareil photo ne tourne que pendant une séance (aucun flux sur l'écran d'accueil ; reprise ~1 s avant
  la caméra). Un reflex Canon reçoit un « reste allumé » toutes les 5 s pour ne pas se mettre en veille.
- Écran d'accueil sans contact pendant 1 min : luminosité réduite et animations figées ; un toucher réveille tout.
- Animations limitées à 20 images/s, écran demandé à 60 Hz.
- Recherche réseau des appareils Wi-Fi (CCAPI) une fois par minute au plus, imprimante absente sondée de moins en moins
  souvent.

### Recharge pendant l'événement

La tablette recharge et pilote l'appareil photo et l'imprimante par le même port USB-C. Il faut un **hub USB-C avec
alimentation (Power Delivery « pass-through ») qui accepte la charge en mode hôte (OTG)**, branché sur un chargeur
**PD d'au moins 45 W** (la tablette en prend 15-25 W, le hub et ses ports le reste). Un hub sans PD, ou un chargeur
USB-A, ne charge pas pendant que la tablette est hôte. Vérification : `adb shell dumpsys battery` doit montrer
`AC powered: true` ou `USB powered: true` et un `status: 2` (en charge) avec la borne en marche.
Le reflex doit être alimenté par son propre adaptateur secteur (coupleur DC), pas par le hub.

Mesurer : `tools/energy-measure.sh <nom> 300 <numéro-de-série>` (résultats dans `build/energy/<nom>/summary.txt`).
