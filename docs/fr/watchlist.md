---
title: Liste de surveillance et alertes
description: "Surveillez des aéronefs, des vols, des codes squawk et des zones, et recevez une notification quand ils apparaissent."
permalink: /fr/watchlist
translation_key: watchlist
lang: fr
source_hash: 26c93039e7a29140
---
# Liste de surveillance et alertes
{: #watchlist }

Une surveillance garde un œil sur quelque chose pour vous : un aéronef, un vol, un code squawk ou une zone. La liste de surveillance du serveur vérifie vos surveillances, et l’onglet **Surveillance** affiche chacune avec ce que la dernière vérification a trouvé. Activez la notification d’une surveillance et l’application vous prévient quand cela apparaît.

## Ajouter une surveillance
{: #add }

<a class="guide-shot" href="/assets/images/watchlist/add-watch.webp"><img src="/assets/images/watchlist/add-watch.webp" width="540" height="1200" loading="lazy" alt="La boîte de dialogue pour ajouter une surveillance, avec les quatre types"></a>

Appuyez sur le bouton **+** de l’onglet Surveillance et choisissez un type :

- **Aéronef (code hex)** : un aéronef par son code hex, l’adresse OACI 24 bits comme `3C6589`. Vous pouvez aussi appuyer sur **Ajouter à la liste de surveillance** dans les détails d’un aéronef sur la carte.
- **Vol (indicatif)** : un vol par l’indicatif qu’il émet, comme `DLH400`.
- **Code transpondeur (SQUAWK)** : tout aéronef qui émet un code squawk, comme `7700` pour les urgences.
- **Position (rayon)** : les aéronefs près d’un lieu, voir plus bas.

Chaque surveillance peut avoir une note, pour vous rappeler pourquoi vous l’avez ajoutée.

Les surveillances par squawk et par position font partie du niveau Pro. Voir [Gratuit et Pro](/fr/getting-started#free-and-pro).

### Surveillances de position
{: #location }

Une surveillance de position compte les aéronefs dans un rayon autour d’un point. Saisissez des coordonnées ou un nom de lieu et appuyez sur **Résoudre**, ou appuyez sur **Utiliser ma position**. Donnez-lui ensuite une étiquette et choisissez le rayon. Le plus petit rayon est de 2 km ; sa taille maximale dépend de votre forfait.

Pour ne compter que les aéronefs à certaines altitudes, remplissez **Min.**, **Max.** ou les deux sous **Altitude**. Un champ laissé vide affiche « Aucune limite » et n’en fixe aucune. Les altitudes vont de 0 à 60 000 ft et suivent vos **Unités des aéronefs** : mètres avec Métrique, pieds sinon.

Vous pouvez aussi appuyer longuement sur la carte pour surveiller la zone autour de ce point. Avec **Mettre en évidence les surveillés** activé, la carte affiche la zone de chaque surveillance de position avec son étiquette : appuyez sur le point en son centre ou sur l’étiquette pour ouvrir les détails de la surveillance, ou appuyez longuement sur le point pour modifier la zone. Si le point se trouve sur un aéroport, appuyer dessus ouvre l’aéroport ; appuyez sur l’étiquette pour ouvrir la surveillance. Modifier la zone ou la plage d’altitude par la suite, par exemple avec **Modifier** dans la section **Zone** des détails de la surveillance, recalcule les 7 derniers jours et supprime l’historique plus ancien. Tant que l’application attend le nouvel historique, **Activité, 7 derniers jours** affiche « Recalcul des 7 derniers jours… ».

## Recevoir des notifications
{: #notifications }

Les notifications sont désactivées pour une nouvelle surveillance. Ouvrez la surveillance et appuyez sur **Notifier : désactivé** pour passer à **Notifier : activé**.

Vous recevez une notification quand une surveillance passe de rien à quelque chose : un aéronef est repéré, un indicatif est en vol, un code squawk est émis ou des aéronefs apparaissent dans votre zone. La notification ne se répète que si la surveillance n’a rien vu entre-temps. Si quelque chose correspond déjà lors de la toute première vérification de la surveillance, cette première correspondance ne déclenche pas de notification.

Une alerte affiche le type, l’immatriculation, l’altitude et la vitesse de l’aéronef quand ils sont connus, ainsi qu’une photo avec le nom de son photographe quand il y en a une. Si l’alerte identifie un aéronef, appuyez dessus pour afficher cet aéronef sur la carte.

Quand de nombreuses alertes arrivent en même temps, l’application en affiche quelques-unes et résume les autres sous « Alertes de liste de surveillance manquées ». Appuyez sur ce résumé pour ouvrir la liste de surveillance.

Les alertes utilisent le groupe de canaux de notification « Alertes de liste de surveillance », avec un canal par type de surveillance : « Alertes d’aéronef », « Alertes d’indicatif », « Alertes de position » et « Alertes squawk ». Le résumé utilise le canal « Alertes manquées ». Android doit autoriser les notifications de l’application. Voir [Je ne reçois pas d’alertes](/fr/faq#no-alerts).

## Fréquence de synchronisation
{: #interval }

C’est le serveur qui vérifie vos surveillances, pas l’application. L’application récupère les résultats en arrière-plan, quand elle dispose d’une connexion réseau, et c’est à ce moment que vos alertes arrivent. Réglez la fréquence dans **Paramètres** › **Général** › **Synchronisation en arrière-plan** :

- **Rapide** : environ toutes les 15 minutes. Consomme plus de batterie. Pro uniquement.
- **Équilibrée** : environ toutes les heures.
- **Lente** : environ toutes les 6 heures. Économise la batterie, mais les alertes arrivent en retard.

Tant que vous n’avez rien choisi, Pro utilise **Rapide** et le niveau gratuit **Équilibrée**.

L’application se synchronise aussi quand vous ouvrez la liste de surveillance et que la dernière synchronisation date de plus de 15 minutes. Tirez la liste vers le bas pour synchroniser immédiatement.

Une surveillance que le serveur n’a pas encore prise en charge affiche « En attente du serveur ». Si la liste de surveillance du serveur n’est pas disponible, la liste affiche « Les surveillances ne sont pas suivies pour le moment ». Le suivi reprend dès que l’application joint le serveur.

## Détails d’une surveillance
{: #details }

Appuyez sur une surveillance pour voir :

- **Aéronefs correspondants** : ce que la dernière vérification a trouvé. Appuyez sur l’un d’eux pour voir ses détails.
- **Activité, 7 derniers jours** : une grille horaire des moments où la surveillance a vu quelque chose.
- **Pic d’aéronefs par heure, 30 jours** : pour les surveillances par squawk et par position, une colonne par jour avec le plus grand nombre d’aéronefs compté par le serveur en une heure de ce jour. L’heure la plus chargée des 30 jours s’affiche au-dessus du graphique.
- **Zone** : pour les surveillances de position, le centre, le rayon et la plage d’altitude. Appuyez sur **Modifier** pour les changer.

Pour une surveillance de position, appuyez sur une heure dans **Activité, 7 derniers jours**, puis sur **Carte** dans la fiche de l’heure. La carte s’ouvre en pause à cette heure et rejoue tous les aéronefs qui ont volé dans le cercle de la surveillance. Passez aux autres jours des 7 derniers jours avec **Jour précédent** et **Jour suivant**. Une puce **Aéronefs en vol uniquement** sous la barre de date rappelle que les aéronefs stationnés dans la zone ne sont pas rejoués. Appuyez sur un aéronef pour le mettre en évidence, puis **Vol complet** affiche tout son vol, y compris hors du cercle. Retour ramène à la lecture de la zone au même moment. Hormis l’aéronef mis en évidence, chaque aéronef ne montre que les 20 dernières minutes de sa trace. **Toute la journée** dans le menu ⋮ (**Plus d’options de lecture**) charge le reste de la journée et montre toutes les traces sur toute la journée. La lecture de la zone fait partie du niveau Pro. Voir [Gratuit et Pro](/fr/getting-started#free-and-pro).

Le menu **Plus** contient **Modifier la note**, **Modifier la zone** pour les surveillances de position, et **Supprimer la surveillance**.

## Limites
{: #limits }

Le niveau gratuit vérifie un nombre limité de surveillances, indiqué par « X surveillances gratuites sur Y utilisées ». Les surveillances au-delà de la limite restent dans votre liste avec la mention « Non vérifié, au-delà de ta limite ». Ce sont les premières surveillances ajoutées qui sont vérifiées. Pro les vérifie toutes.
