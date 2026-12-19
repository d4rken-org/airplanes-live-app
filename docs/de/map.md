---
title: Karte
description: "Die Live-Karte nutzen: Flugzeugdetails, Beschriftungen und Filter, einem Flugzeug folgen, Verlaufswiedergabe und die AR-Ansicht."
permalink: /de/map
translation_key: map
lang: de
source_hash: 13733421537f972d
---
# Karte
{: #map }

Die Karte zeigt die Flugzeuge, die airplanes.live gerade empfängt. Herausgezoomt zeigt die App nur einen Teil der Flugzeuge im sichtbaren Bereich und sagt das auch („Es werden X von Y Flugzeugen angezeigt. Zoome hinein, um mehr zu sehen.“). Zoome hinein, um alle zu sehen.

Die Schaltflächen am Kartenrand:

- **Kartensteuerung**: Optionen für Anzeige und Beschriftungen, siehe unten.
- **Flugzeugliste**: eine Liste der Flugzeuge im sichtbaren Bereich. Filtere sie nach Text, auf **Beobachtet**, nach **Militär**, **Kategorie** und **Ausgewählt & angeheftet** und sortiere sie nach Rufzeichen, Typ, Höhe oder Geschwindigkeit. Siehe die Filter unten.
- **Mein Standort**: verschiebt die Karte dorthin, wo du bist. Beim ersten Mal fragt die App nach deinem ungefähren Standort.
- **AR-Ansicht**: siehe [AR-Ansicht](#ar-view). Sie erscheint nur auf Geräten mit den nötigen Bewegungssensoren.
- **Vollbild**: gibt der Karte den ganzen Bildschirm.

## Flugzeugdetails
{: #aircraft-details }

Tippe auf ein Flugzeug, um seine Details zu öffnen: Route (von und nach), Registrierung, Hexcode, Flugzeugmuster, Betreiber, Land, Höhe, Geschwindigkeit, Squawk und mehr, mit einem Foto von Planespotters.net, wenn es eines gibt. Ein Banner warnt vor den Notfall-Squawk-Codes 7500, 7600 und 7700. Tippe auf das ⓘ neben einem Abschnittstitel, etwa **Flugzeug** oder **Flugdaten**, um zu sehen, was seine Begriffe bedeuten.

<a class="guide-shot" href="/assets/images/map/aircraft-details.webp"><img src="/assets/images/map/aircraft-details.webp" width="540" height="1200" loading="lazy" alt="Details eines Flugzeugs auf der Karte mit Flugdaten und letzter Flugspur"></a>

In den Details kannst du:

- **Verfolgen**: Die Karte behält das Flugzeug im Blick, bis du auf **Verfolgen beenden** tippst.
- **Zur Merkliste hinzufügen**. Stelle die neue Beobachtung auf **Benachrichtigung: an**, um einen Alarm zu bekommen, wenn das Flugzeug wieder gesichtet wird. Siehe [Merkliste und Alarme](/de/watchlist).
- Einen Link zum Flugzeug auf globe.airplanes.live teilen.
- Den **Verlauf** öffnen, siehe unten.

**Letzte Flüge** listet die letzten 3 Flüge des Flugzeugs auf, die neuesten zuerst, und **Alle Flüge** öffnet jeden Flug der letzten 7 Tage, nach Tagen gruppiert. Tippe auf einen Flug in **Letzte Flüge** oder **Alle Flüge**, um seinen **Verlauf** zu öffnen. Bei einem Flugzeug in der Luft steht der aktuelle Flug oben und zeigt nur, was gesehen wurde: den Abflughafen nur, wenn der Start gesehen wurde, und kein Ziel, bis der Flug endet. Eine Zeile zeigt die Flughafencodes eines gesehenen Starts oder einer gesehenen Landung, „nahe“ und einen Code, wenn das Flugzeug nur in der Nähe dieses Flughafens gesehen wurde, und „?“, wenn kein Flughafen bekannt ist. Wurde der Start oder die Landung nicht gesehen, steht **Gesehen** vor den Zeiten, und Zeiten und Dauer umfassen nur den gesehenen Teil. „+1“ kennzeichnet eine Landung am nächsten Tag und **Früherer Verlauf nicht gespeichert** einen Flug, der vor den gespeicherten 7 Tagen begann. Die Zeiten sind in der Zeitzone deines Telefons. Die Liste gehört zur Pro-Stufe, siehe [Kostenlos und Pro](/de/getting-started#free-and-pro). In der kostenlosen Stufe zeigt der Abschnitt gesperrt, wie viele Flüge es in den letzten 7 Tagen gab. Tippe darauf, um den Upgrade-Bildschirm zu öffnen.

## Kartensteuerung
{: #map-controls }

<a class="guide-shot" href="/assets/images/map/map-controls.webp"><img src="/assets/images/map/map-controls.webp" width="540" height="1200" loading="lazy" alt="Die Kartensteuerung mit Optionen für Anzeige und Beschriftung"></a>

**Kartenlegende** ganz oben erklärt die Farben und Symbole der Karte: die Höhenfarben, das Symbol für Flugzeuge unbekannter Art, die Abzeichen für Militär und Beobachtete, den geflogenen Weg, den vorhergesagten Weg, die gestrichelte Linie über eine Strecke ohne Empfang und die Bereiche, die du beobachtest. Zeigt die Live-Karte die Ebene **Wind**, erklärt die Legende auch die Windpfeile, die Höhe, die sie zeigen, und die Farben des Jetstreams. Zeigt die Live-Karte die Ebene **SIGMETs**, listet die Legende auch die Farben der Gefahren auf.

**Anzeige**

- **Alle Spuren**: den letzten Weg jedes Flugzeugs anzeigen.
- **Flugweg vorhersagen**: eine gepunktete Linie vom ausgewählten Flugzeug zu seinem Ziel zeichnen, entlang des Wegs früherer Flüge mit diesem Rufzeichen, sonst direkt zum Zielflughafen. Sie erscheint nur, solange das Flugzeug in der Luft ist und in diese Richtung fliegt, und nicht im Verlauf. Sie kann falsch sein. Gehört zur Pro-Stufe, siehe [Kostenlos und Pro](/de/getting-started#free-and-pro). In der kostenlosen Stufe erscheint die Option gesperrt und zeigt **PRO**. Tippe darauf, um den Upgrade-Bildschirm zu öffnen.
- **Militär hervorheben**: Militärflugzeuge mit einem Abzeichen markieren.
- **Beobachtete hervorheben**: Flugzeuge, die zu deinen Beobachtungen passen, mit einem Abzeichen markieren und die beobachteten Bereiche mit ihren Bezeichnungen umranden.

**Beschriftungen**

- **Rufzeichen** (oder der Hexcode, wenn das Flugzeug keines sendet), **Flugzeugtyp**, **Höhe**, **Geschwindigkeit**, **Länderflagge**, **Registrierung** und **Airline** legen fest, was die Beschriftungen zeigen. Jedes lässt sich für sich ein- und ausschalten; bei einer Neuinstallation sind zu Beginn alle aus.
- **Länderflagge**, **Registrierung** und **Airline** gehören zur Pro-Stufe. Siehe [Kostenlos und Pro](/de/getting-started#free-and-pro). Sobald die App deinen aktuellen Zugang geladen hat, erscheinen diese Optionen in der kostenlosen Stufe gesperrt. Tippe auf eine, um den Upgrade-Bildschirm zu öffnen.
- Die Flagge des Landes, in dem das Flugzeug registriert ist, steht vor der ersten Zeile der Beschriftung. Flugzeuge ohne zugewiesene ICAO-Adresse bekommen keine Flagge. Der Name der Airline steht in einer eigenen Zeile unter dem Rufzeichen, gekürzt, wenn er lang ist, und nur Flüge von Airlines haben eine. Die Registrierung steht in der Zeile des Flugzeugtyps, etwa „A320 D-AIUA“.
- Sind alle aus, zeigt die Karte keine Flugzeugbeschriftungen, und ein angetipptes Flugzeug zeigt trotzdem sein Rufzeichen. Die Bezeichnungen der beobachteten Bereiche richten sich nach **Beobachtete hervorheben**.

**Ebenen**

- Ebenen zeigen Wetter- und Luftrauminformationen über der Karte, etwa **Regenradar** und **Luftraum**. Der Abschnitt listet die Ebenen, die gerade angeboten werden, und sie sind nicht überall verfügbar. Einige Ebenen gehören zur Pro-Stufe. Zeigt eine Ebene **PRO**, öffnet ein Tippen darauf den Upgrade-Bildschirm. Siehe [Kostenlos und Pro](/de/getting-started#free-and-pro).
- **Wind**: Windpfeile, deren Höhe dem Zoom folgt: FL340 bei herausgezoomter Karte, FL180 und FL100 über einem Land oder einer Region, **Boden** auf Stadtebene. Ein kleines Label oben links auf der Karte, wo die Quellenangaben der Karte erscheinen, nennt die Höhe, etwa „Wind FL340“. Bei herausgezoomter Karte zeigt eine farbige Fläche den Jetstream, das Band der stärksten Winde auf FL340. Der Wind ist eine Vorhersage, und die **Kartenlegende** zeigt, für welche Zeit sie gilt. Nutze sie nicht zur Navigation.
- **SIGMETs**: amtliche Wetterwarnungen für die Luftfahrt, weltweit herausgegeben von nationalen Wetterdiensten. Sie markieren Gebiete mit Gewittern, Turbulenz, Vereisung, Vulkanasche und anderen Gefahren, nach Gefahr eingefärbt, und die **Kartenlegende** nennt die Farben. Ist die Karte auf eine Region gezoomt, nennt ein Label die Gefahr und die Flugflächen, manchmal mit einem Zusatz, etwa „EMBD TS FL480“ für eingelagerte Gewitter bis FL480. Jede Warnung gilt einige Stunden. SIGMETs gehören zur Pro-Stufe. Nutze sie nicht zur Navigation.
- **Regenradar-Deckkraft** unter **Einstellungen** › **Karte** legt fest, wie stark das Regenradar die Karte verdeckt, und eine Vorschau zeigt das Ergebnis.

**Auswahl**

- **Mehrfachauswahl**: Antippen heftet Flugzeuge an, statt ihre Details zu öffnen. Du kannst bis zu 100 Flugzeuge anheften. Tippe auf den Chip „angeheftet“, um sie zu lösen.

Ganz unten öffnet **Auf airplanes.live öffnen** dieselbe Ansicht auf globe.airplanes.live in deinem Browser, und **Karte zurücksetzen** löscht Anheftungen und Auswahl und zoomt auf die ganze Welt heraus.

**Filter in der Flugzeugliste**

- **Militär**: Flugzeuge ausblenden, die nicht militärisch sind. Ausgewählte und angeheftete Flugzeuge bleiben sichtbar.
- **Kategorie**: ein Menü mit **Flugzeuge**, **Hubschrauber**, **Segelflugzeuge**, **Ballone**, **Drohnen**, **Bodenfahrzeuge** und **Unbekannt**; die Karte zeigt nur die gewählten Arten. **Alle Kategorien** schaltet diesen Filter aus. Ausgewählte und angeheftete Flugzeuge bleiben sichtbar.
- **Ausgewählt & angeheftet**: alle anderen Flugzeuge ausblenden. Wähle vorher Flugzeuge aus oder hefte sie an.

Jeder aktive Filter erscheint als Chip auf der Karte; tippe auf den Chip, um den Filter auszuschalten. Wenn keine Flugzeuge passen, schaltet **Filter entfernen** in der Liste alle Filter aus. **Militär** und **Kategorie** bleiben nach einem Neustart der App gesetzt; der Textfilter und **Beobachtet** werden zurückgesetzt.

Den Grundstil der Karte legst du unter **Einstellungen** › **Karte** › **Kartenstil** fest. **Automatisch (hell oder dunkel)** folgt dem Design der App. Die anderen Stile gehören zur Pro-Stufe. Siehe [Kostenlos und Pro](/de/getting-started#free-and-pro).

## Verlauf
{: #history }

**Verlauf** spielt ab, wo ein Flugzeug in den letzten 7 Tagen geflogen ist. Blättere mit **Vorheriger Tag** und **Nächster Tag** durch die Tage, ziehe den Schieberegler **Tageszeit** oder tippe auf **Abspielen** und wähle eine Wiedergabegeschwindigkeit.

Sind Flugzeuge angeheftet, heißt die Schaltfläche des ausgewählten Flugzeugs **Verlauf +N angeheftet** und spielt die angehefteten Flugzeuge mit ab. Ist nichts ausgewählt, spielt **Verlauf von N angehefteten** auf der Karte nur die angehefteten ab. Das ausgewählte Flugzeug ist zu Beginn hervorgehoben. Tippe auf ein anderes Flugzeug, um stattdessen dieses hervorzuheben, oder tippe auf die Karte, um die Hervorhebung aufzuheben. Das hervorgehobene Flugzeug zeigt seine Spur über den ganzen Tag oder über den Flug, den **Statistik** zeigt (siehe unten), der noch nicht geflogene Teil abgedunkelt. Jedes andere Flugzeug zeigt nur die letzten 20 Minuten seiner Spur. Bei einer Wiedergabe mit mehreren Flugzeugen tippe auf ⋮ (**Weitere Wiedergabeoptionen**) neben **Verfolgen** und schalte **Ganzer Tag** ein, um alle Spuren über den ganzen Tag zu sehen. Ohne Hervorhebung zeigt jede Spur ihre Höhenfarben; ist eines hervorgehoben, werden die anderen Spuren grau. Ein Verlauf, der aus einem Alarm oder einer Stunde einer Flugzeugbeobachtung geöffnet wird, zeigt nur dieses Flugzeug.

Der Verlauf lädt Stunde für Stunde. Teile des Tages, die noch laden, erscheinen auf der Zeitleiste schraffiert, und wenn das Laden fehlschlägt, erscheint eine Schaltfläche für einen neuen Versuch. Bei sehr vielen Flugzeugen werden die Spuren vereinfacht, und unter der Datumsleiste erscheint ein Chip **Vereinfachte Spuren**. Tippe auf einen Chip, um zu sehen, was er bedeutet.

Ist ein Flugzeug hervorgehoben, zeigt **Statistik** im Menü ⋮ in seinen Details Diagramme seiner Höhe und Geschwindigkeit über den Flug zur Wiedergabezeit, und die Zeitleiste dunkelt den Rest des Tages ab. Die Flüge sind dieselben, die **Letzte Flüge** und **Alle Flüge** für das Flugzeug auflisten. Die Diagramme umfassen den ganzen Flug mit ein paar Minuten davor und danach, auch über Mitternacht hinaus, wo die Zeitachse das Datum zeigt. Tippe auf ein Diagramm oder ziehe darauf, um die Wiedergabe zu verschieben, auch auf den vorherigen oder nächsten Tag; Empfangslücken unterbrechen die Linien, und unbekannte Höhen erscheinen schraffiert. **Abspielen** läuft in den nächsten Tag weiter, solange der Flug andauert. Wische die Details nach oben für **Dieser Flug**: **Gestartet**, **Gelandet**, **Flugzeit**, **Geflogene Strecke**, **Max. Höhe** und **Max. Geschwindigkeit**. Ein Start oder eine Landung, die nicht gesehen wurde, zeigt „Nicht gesehen“, ein Start vor dem gespeicherten Verlauf „Früherer Verlauf nicht gespeichert“ und die Landung eines Flugs, der noch in der Luft ist, „Im Flug“. **Flugzeit** erscheint nur, wenn beides gesehen wurde. **Geflogene Strecke**, **Max. Höhe** und **Max. Geschwindigkeit** erscheinen, sobald die Positionen des Flugs geladen sind, und noch nicht geladene Teile erscheinen in den Diagrammen schraffiert. Solange die Flugliste nicht verfügbar ist, zeigt **Statistik** „Die Flüge sind noch nicht verfügbar“ oder „Flüge konnten nicht geladen werden“, und die Schaltfläche für einen neuen Versuch fragt sie erneut an. Die Wiedergabe des Bereichs einer Standortbeobachtung hat keine **Statistik**.

Um alle Flugzeuge im Bereich einer Standortbeobachtung abzuspielen, siehe [Details einer Beobachtung](/de/watchlist#details).

Der Verlauf gehört zur Pro-Stufe. Siehe [Kostenlos und Pro](/de/getting-started#free-and-pro).

## Einen Bereich beobachten
{: #watch-area }

Drücke lange auf die Karte, um den Bereich um diese Stelle zu beobachten. Die App öffnet **Diesen Bereich beobachten** mit bereits eingetragenem Standort. Ist **Beobachtete hervorheben** eingeschaltet, zeigt jeder beobachtete Bereich seine Bezeichnung neben dem Punkt in seiner Mitte, darunter, wo Platz ist. Tippe auf den Punkt oder die Bezeichnung, um die Details der Beobachtung zu öffnen, oder drücke lange auf den Punkt, um den Bereich zu ändern. Liegt der Punkt auf einem Flughafen, öffnet ein Tippen darauf den Flughafen; tippe für die Beobachtung auf die Bezeichnung. Standortbeobachtungen gehören zur Pro-Stufe. Siehe [Merkliste und Alarme](/de/watchlist#location).

## AR-Ansicht
{: #ar-view }

Die AR-Ansicht zeigt das Kamerabild mit Beschriftungen für die Flugzeuge in dieser Richtung. Sie braucht Kamerazugriff, um den Himmel zu zeigen, und Standortzugriff, um Flugzeuge in deiner Nähe zu finden. Tippe auf eine Beschriftung, um dieses Flugzeug auf der Karte zu öffnen.

Mit dem Reichweitenregler wählst du, wie weit du schauen willst, von 1 bis 50 NM. Pro erlaubt eine größere Reichweite als die kostenlose Stufe.

Wenn Beschriftungen in die falsche Richtung zeigen, muss dein Kompass kalibriert werden: Tippe in der AR-Ansicht auf **Hilfe** und bewege dein Handy in Form einer Acht. Siehe [Die AR-Beschriftungen zeigen in die falsche Richtung](/de/faq#ar-calibration).
