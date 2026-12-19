---
title: Carte
description: "Utilisez la carte en direct : détails des aéronefs, étiquettes et filtres, suivi d’un aéronef, relecture de l’historique et vue AR."
permalink: /fr/map
translation_key: map
lang: fr
source_hash: 13733421537f972d
---
# Carte
{: #map }

La carte affiche les aéronefs qu’airplanes.live reçoit en ce moment. En vue dézoomée, l’application n’affiche qu’une partie des aéronefs visibles et l’indique (« Affichage de X sur Y aéronefs. Zoome pour en voir davantage. »). Zoomez pour les voir tous.

Les boutons au bord de la carte :

- **Contrôles de la carte** : options d’affichage et d’étiquettes, voir plus bas.
- **Liste des aéronefs** : la liste des aéronefs visibles. Filtrez-la par texte, sur les aéronefs **Surveillés**, par **Militaire**, **Catégorie** et **Sélectionnés et épinglés**, et triez-la par indicatif, type, altitude ou vitesse. Voir les filtres plus bas.
- **Ma position** : déplace la carte là où vous êtes. L’application demande votre position approximative la première fois.
- **Vue AR** : voir [Vue AR](#ar-view). Ce bouton n’apparaît que sur les appareils dotés des capteurs de mouvement nécessaires.
- **Plein écran** : donne tout l’écran à la carte.

## Détails d’un aéronef
{: #aircraft-details }

Appuyez sur un aéronef pour ouvrir ses détails : route (départ et arrivée), immatriculation, code hex, cellule, opérateur, pays, altitude, vitesse, squawk et plus encore, avec une photo de Planespotters.net quand il en existe une. Un bandeau avertit des codes squawk d’urgence 7500, 7600 et 7700. Appuyez sur le ⓘ à côté du titre d’une section, comme **Aéronef** ou **Données de vol**, pour voir ce que signifient ses termes.

<a class="guide-shot" href="/assets/images/map/aircraft-details.webp"><img src="/assets/images/map/aircraft-details.webp" width="540" height="1200" loading="lazy" alt="Détails d’un aéronef sur la carte, avec ses données de vol et sa trace récente"></a>

Depuis les détails, vous pouvez :

- **Suivre** l’aéronef, pour que la carte le garde en vue, jusqu’à ce que vous appuyiez sur **Ne plus suivre**.
- **Ajouter à la liste de surveillance**. Passez la nouvelle surveillance sur **Notifier : activé** pour recevoir une alerte quand l’aéronef est à nouveau repéré. Voir [Liste de surveillance et alertes](/fr/watchlist).
- Partager un lien vers l’aéronef sur globe.airplanes.live.
- Ouvrir son **Historique**, voir plus bas.

**Vols récents** liste les 3 derniers vols de l’aéronef, du plus récent au plus ancien, et **Tous les vols** ouvre tous les vols des 7 derniers jours, regroupés par jour. Appuyez sur un vol dans **Vols récents** ou **Tous les vols** pour ouvrir son **Historique**. Pour un aéronef en vol, le vol en cours apparaît en haut et ne montre que ce qui a été vu : l’aéroport de départ seulement si le décollage a été vu, et aucune destination tant que le vol n’est pas terminé. Une ligne montre les codes d’aéroport d’un décollage ou d’un atterrissage vu, « près de » et un code quand l’aéronef n’a été vu qu’à proximité de cet aéroport, et « ? » quand aucun aéroport n’est connu. Si le décollage ou l’atterrissage n’a pas été vu, **Vu** précède les heures, et les heures et la durée ne couvrent que la partie vue. « +1 » signale un atterrissage le lendemain, et **Historique antérieur non conservé** un vol commencé avant les 7 jours conservés. Les heures sont dans le fuseau horaire de votre téléphone. La liste fait partie du niveau Pro, voir [Gratuit et Pro](/fr/getting-started#free-and-pro). Au niveau gratuit, la section affiche, verrouillé, le nombre de vols des 7 derniers jours. Appuyez dessus pour ouvrir l’écran de mise à niveau.

## Contrôles de la carte
{: #map-controls }

<a class="guide-shot" href="/assets/images/map/map-controls.webp"><img src="/assets/images/map/map-controls.webp" width="540" height="1200" loading="lazy" alt="Les contrôles de la carte avec les options d’affichage et d’étiquettes"></a>

**Légende de la carte**, tout en haut, explique les couleurs et les symboles de la carte : les couleurs d’altitude, l’icône des aéronefs de type inconnu, les badges des militaires et des surveillés, la trajectoire parcourue, la trajectoire prévue, la ligne en pointillés sur un tronçon sans réception et les zones que vous surveillez. Quand la carte en direct affiche le calque **Vent**, elle explique aussi les barbules de vent, le niveau qu’elles montrent et les couleurs du courant-jet. Quand la carte en direct affiche le calque **SIGMET**, la légende liste aussi les couleurs de chaque phénomène.

**Affichage**

- **Tous les tracés** : afficher la trajectoire récente de chaque aéronef.
- **Prédire la trajectoire** : tracer une ligne de points de l’aéronef sélectionné vers sa destination, là où sont allés les vols précédents sous cet indicatif, sinon directement vers l’aéroport de destination. Elle n’apparaît que tant que l’aéronef est en vol et se dirige dans ce sens, et pas dans l’historique. Elle peut être inexacte. Fait partie du niveau Pro, voir [Gratuit et Pro](/fr/getting-started#free-and-pro). Au niveau gratuit, l’option apparaît verrouillée et affiche **PRO**. Appuyez dessus pour ouvrir l’écran de mise à niveau.
- **Mettre en évidence les militaires** : marquer les aéronefs militaires d’un badge.
- **Mettre en évidence les surveillés** : marquer d’un badge les aéronefs qui correspondent à vos surveillances et entourer les zones que vous surveillez avec leurs étiquettes.

**Étiquettes**

- **Indicatif** (ou le code hex quand l’aéronef n’en émet pas), **Type d’aéronef**, **Altitude**, **Vitesse**, **Drapeau du pays**, **Immatriculation** et **Compagnie** choisissent ce qu’affichent les étiquettes. Chacune s’active ou se désactive indépendamment ; sur une nouvelle installation, toutes sont désactivées au départ.
- **Drapeau du pays**, **Immatriculation** et **Compagnie** font partie du niveau Pro. Voir [Gratuit et Pro](/fr/getting-started#free-and-pro). Une fois que l’application a chargé votre accès actuel, ces options apparaissent verrouillées au niveau gratuit. Appuyez sur l’une d’elles pour ouvrir l’écran de mise à niveau.
- Le drapeau du pays où l’aéronef est immatriculé se place avant la première ligne de l’étiquette. Les aéronefs sans adresse OACI attribuée n’ont pas de drapeau. Le nom de la compagnie occupe sa propre ligne sous l’indicatif, abrégé s’il est long, et seuls les vols de compagnie en ont un. L’immatriculation se place sur la ligne du type d’aéronef, comme « A320 D-AIUA ».
- Quand toutes sont désactivées, la carte n’affiche aucune étiquette d’aéronef, et un aéronef sur lequel vous appuyez affiche quand même son indicatif. Les étiquettes des zones que vous surveillez suivent **Mettre en évidence les surveillés**.

**Calques**

- Les calques affichent des informations météo et d’espace aérien sur la carte, comme **Radar de pluie** et **Espace aérien**. La section liste les calques proposés pour le moment, et ils ne sont pas disponibles partout. Certains calques font partie du niveau Pro. Si un calque affiche **PRO**, appuyer dessus ouvre l’écran de mise à niveau. Voir [Gratuit et Pro](/fr/getting-started#free-and-pro).
- **Vent** : barbules de vent dont le niveau suit le zoom : FL340 carte dézoomée, FL180 et FL100 sur un pays ou une région, **Sol** à l’échelle d’une ville. Une petite étiquette en haut à gauche de la carte, là où s’affichent les crédits de la carte, indique le niveau, par exemple « Vent FL340 ». Carte dézoomée, des couleurs montrent le courant-jet, la bande des vents les plus forts au FL340. Le vent est une prévision, et **Légende de la carte** indique l’heure pour laquelle elle vaut. Ne l’utilisez pas pour la navigation.
- **SIGMET** : avertissements météo officiels pour l’aviation, émis dans le monde entier par les services météorologiques nationaux. Ils délimitent des zones d’orages, de turbulence, de givrage, de cendres volcaniques et d’autres phénomènes dangereux, colorées selon le phénomène, et **Légende de la carte** indique les couleurs. Carte zoomée sur une région, une étiquette indique le phénomène et les niveaux de vol, parfois avec un qualificatif, par exemple « EMBD TS FL480 » pour des orages noyés jusqu’au FL480. Chaque avertissement est valable quelques heures. Les SIGMET font partie du niveau Pro. Ne les utilisez pas pour la navigation.
- **Opacité du radar de pluie** dans **Paramètres** › **Carte** règle à quel point le radar de pluie recouvre la carte, et un aperçu montre le résultat.

**Sélection**

- **Sélection multiple** : appuyer sur des aéronefs les épingle au lieu d’ouvrir leurs détails. Vous pouvez épingler jusqu’à 100 aéronefs. Appuyez sur la puce « épinglés » pour les retirer.

En bas, **Ouvrir sur airplanes.live** ouvre la même vue sur globe.airplanes.live dans votre navigateur, et **Réinitialiser la carte** efface les épingles et la sélection, puis dézoome sur le monde entier.

**Filtres de la liste des aéronefs**

- **Militaire** : masquer les aéronefs qui ne sont pas militaires. Les aéronefs sélectionnés et épinglés restent visibles.
- **Catégorie** : un menu avec **Avions**, **Hélicoptères**, **Planeurs**, **Ballons**, **Drones**, **Véhicules au sol** et **Inconnus** ; la carte n’affiche que les types choisis. **Toutes les catégories** désactive ce filtre. Les aéronefs sélectionnés et épinglés restent visibles.
- **Sélectionnés et épinglés** : masquer tous les autres aéronefs. Sélectionnez ou épinglez d’abord des aéronefs.

Chaque filtre actif apparaît sous forme de puce sur la carte ; appuyez sur la puce pour désactiver le filtre. Quand aucun aéronef ne correspond, **Effacer les filtres** dans la liste les désactive tous. **Militaire** et **Catégorie** restent réglés au redémarrage de l’application ; le filtre de texte et **Surveillés** sont réinitialisés.

Le style de base de la carte se règle dans **Paramètres** › **Carte** › **Style de carte**. **Automatique (clair ou sombre)** suit le thème de l’application. Les autres styles font partie du niveau Pro. Voir [Gratuit et Pro](/fr/getting-started#free-and-pro).

## Historique
{: #history }

**Historique** rejoue les trajets d’un aéronef au cours des 7 derniers jours. Passez d’un jour à l’autre avec **Jour précédent** et **Jour suivant**, faites glisser le curseur **Heure de la journée**, ou appuyez sur **Lecture** et choisissez une vitesse de lecture.

Avec des aéronefs épinglés, le bouton de l’aéronef sélectionné affiche **Historique +N épinglés** et rejoue les aéronefs épinglés avec lui. Sans sélection, **Historique des N épinglés** sur la carte rejoue uniquement les aéronefs épinglés. L’aéronef sélectionné est mis en évidence au départ. Appuyez sur un autre aéronef pour le mettre en évidence à sa place, ou appuyez sur la carte pour retirer la mise en évidence. L’aéronef mis en évidence montre sa trace sur toute la journée, ou sur le vol affiché par **Stats** (voir plus bas), la partie pas encore volée assombrie. Les autres aéronefs ne montrent que les 20 dernières minutes de leur trace. Lors d’une lecture avec plusieurs aéronefs, appuyez sur ⋮ (**Plus d’options de lecture**) à côté de **Suivre** et activez **Toute la journée** pour voir toutes les traces sur toute la journée. Sans mise en évidence, chaque trace garde ses couleurs d’altitude ; quand un aéronef est mis en évidence, les autres traces deviennent grises. L’historique ouvert depuis une alerte ou une heure d’une surveillance d’aéronef ne montre que cet aéronef.

L’historique se charge heure par heure. Les parties de la journée encore en chargement apparaissent hachurées sur la frise, et un bouton pour réessayer apparaît quand le chargement échoue. Avec un très grand nombre d’aéronefs, les traces sont simplifiées et une puce **Traces simplifiées** apparaît sous la barre de date. Appuyez sur une puce pour voir ce qu’elle signifie.

Quand un aéronef est mis en évidence, **Stats** dans le menu ⋮ affiche dans ses détails des graphiques de son altitude et de sa vitesse sur le vol en cours au moment rejoué, et la frise assombrit le reste de la journée. Les vols sont ceux que **Vols récents** et **Tous les vols** listent pour l’aéronef. Les graphiques couvrent tout le vol avec quelques minutes avant et après, y compris après minuit, où l’axe du temps affiche la date. Appuyez sur un graphique ou faites-le glisser pour déplacer la lecture, y compris vers la date précédente ou suivante ; les coupures de réception interrompent les courbes, et les altitudes inconnues apparaissent hachurées. **Lecture** continue sur la date suivante tant que le vol dure. Faites glisser les détails vers le haut pour **Ce vol** : **Décollage**, **Atterrissage**, **Temps de vol**, **Distance parcourue**, **Altitude max.** et **Vitesse max.** Un décollage ou un atterrissage qui n’a pas été vu affiche « Non vu », un décollage antérieur à l’historique conservé « Historique antérieur non conservé », et l’atterrissage d’un vol encore en l’air « En vol ». **Temps de vol** n’apparaît que si les deux ont été vus. **Distance parcourue**, **Altitude max.** et **Vitesse max.** apparaissent une fois les positions du vol chargées, et les parties pas encore chargées apparaissent hachurées sur les graphiques. Tant que la liste des vols n’est pas disponible, **Stats** indique « Les vols ne sont pas encore prêts » ou « Impossible de charger les vols », et le bouton pour réessayer la redemande. Le rejeu de la zone d’une surveillance de position n’a pas de **Stats**.

Pour rejouer tous les aéronefs de la zone d’une surveillance de position, voir [Détails d’une surveillance](/fr/watchlist#details).

L’historique fait partie du niveau Pro. Voir [Gratuit et Pro](/fr/getting-started#free-and-pro).

## Surveiller une zone
{: #watch-area }

Appuyez longuement sur la carte pour surveiller la zone autour de ce point. L’application ouvre **Surveiller cette zone** avec la position déjà remplie. Avec **Mettre en évidence les surveillés** activé, chaque zone que vous surveillez affiche son étiquette à côté du point en son centre, en dessous s’il y a la place. Appuyez sur le point ou l’étiquette pour ouvrir les détails de la surveillance, ou appuyez longuement sur le point pour modifier la zone. Si le point se trouve sur un aéroport, appuyer dessus ouvre l’aéroport ; appuyez sur l’étiquette pour ouvrir la surveillance. Les surveillances de position font partie du niveau Pro. Voir [Liste de surveillance et alertes](/fr/watchlist#location).

## Vue AR
{: #ar-view }

La vue AR affiche l’image de la caméra avec des étiquettes pour les aéronefs situés dans cette direction. Elle a besoin de l’accès à la caméra pour montrer le ciel et de l’accès à la position pour trouver les aéronefs près de vous. Appuyez sur une étiquette pour ouvrir cet aéronef sur la carte.

Utilisez le curseur de portée pour choisir jusqu’où regarder, de 1 à 50 NM. Pro permet une portée plus grande que le niveau gratuit.

Si les étiquettes sont dans la mauvaise direction, votre boussole doit être calibrée : appuyez sur **Aide** dans la vue AR et déplacez votre téléphone en forme de huit. Voir [Les étiquettes AR pointent dans la mauvaise direction](/fr/faq#ar-calibration).
