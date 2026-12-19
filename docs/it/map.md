---
title: Mappa
description: "Usa la mappa in tempo reale: dettagli degli aeromobili, etichette e filtri, seguire un aeromobile, riproduzione della cronologia e vista AR."
permalink: /it/map
translation_key: map
lang: it
source_hash: 13733421537f972d
---
# Mappa
{: #map }

La mappa mostra gli aeromobili che airplanes.live sta ricevendo. Con lo zoom indietro, l’app mostra solo una parte degli aeromobili inquadrati e lo segnala ("Mostrati X di Y aeromobili. Ingrandisci per vederne altri."). Ingrandisci per vederli tutti.

I pulsanti lungo il bordo della mappa:

- **Controlli mappa**: opzioni di visualizzazione e delle etichette, vedi sotto.
- **Lista aeromobili**: un elenco degli aeromobili inquadrati. Filtralo per testo, per aeromobili **Osservati**, per **Militare**, **Categoria** e **Selezionati e fissati**, e ordinalo per nominativo, tipo, altitudine o velocità. Vedi i filtri sotto.
- **La mia posizione**: sposta la mappa dove ti trovi. La prima volta l’app chiede la tua posizione approssimativa.
- **Vista AR**: vedi [Vista AR](#ar-view). Compare solo sui dispositivi con i sensori di movimento necessari.
- **Schermo intero**: dà alla mappa tutto lo schermo.

## Dettagli dell’aeromobile
{: #aircraft-details }

Tocca un aeromobile per aprirne i dettagli: rotta (da e per), immatricolazione, codice hex, cellula, operatore, paese, altitudine, velocità, squawk e altro, con una foto da Planespotters.net quando disponibile. Un banner avvisa dei codici squawk di emergenza 7500, 7600 e 7700. Tocca la ⓘ accanto al titolo di una sezione, come **Aeromobile** o **Dati di volo**, per vedere cosa significano i suoi termini.

<a class="guide-shot" href="/assets/images/map/aircraft-details.webp"><img src="/assets/images/map/aircraft-details.webp" width="540" height="1200" loading="lazy" alt="Dettagli di un aeromobile sulla mappa, con i dati di volo e la traccia recente"></a>

Dai dettagli puoi:

- seguire l’aeromobile con **Segui**, così la mappa lo tiene inquadrato, finché non tocchi **Smetti di seguire**.
- usare **Aggiungi a lista di osservazione**. Imposta la nuova osservazione su **Notifica: attiva** per ricevere un avviso quando l’aeromobile viene avvistato di nuovo. Vedi [Lista di osservazione e avvisi](/it/watchlist).
- condividere un link all’aeromobile su globe.airplanes.live.
- aprire la sua **Cronologia**, vedi sotto.

**Voli recenti** elenca gli ultimi 3 voli dell’aeromobile, dal più recente, e **Tutti i voli** apre tutti i voli degli ultimi 7 giorni, raggruppati per giorno. Tocca un volo in **Voli recenti** o **Tutti i voli** per aprirne la **Cronologia**. Per un aeromobile in volo, il volo in corso è in cima e mostra solo ciò che è stato visto: l’aeroporto di partenza solo se il decollo è stato visto, e nessuna destinazione finché il volo non termina. Una riga mostra i codici aeroportuali di un decollo o di un atterraggio visto, «vicino a» e un codice quando l’aeromobile è stato visto solo vicino a quell’aeroporto, e «?» quando non si conosce nessun aeroporto. Se il decollo o l’atterraggio non è stato visto, **Visto** precede gli orari, e orari e durata coprono solo la parte vista. «+1» indica un atterraggio il giorno dopo, e **Cronologia precedente non conservata** un volo iniziato prima dei 7 giorni conservati. Gli orari sono nel fuso orario del tuo telefono. L’elenco fa parte del piano Pro, vedi [Gratuito e Pro](/it/getting-started#free-and-pro). Nel piano gratuito la sezione mostra, bloccato, quanti voli ci sono stati negli ultimi 7 giorni. Toccalo per aprire la schermata dell’upgrade.

## Controlli mappa
{: #map-controls }

<a class="guide-shot" href="/assets/images/map/map-controls.webp"><img src="/assets/images/map/map-controls.webp" width="540" height="1200" loading="lazy" alt="I controlli della mappa con le opzioni di visualizzazione e delle etichette"></a>

**Legenda della mappa**, in cima, spiega i colori e i simboli della mappa: i colori dell’altitudine, l’icona degli aeromobili di tipo sconosciuto, i badge dei militari e degli osservati, il percorso volato, il percorso previsto, la linea tratteggiata su un tratto senza ricezione e le aree che osservi. Quando la mappa dal vivo mostra la sovrapposizione **Vento**, spiega anche le barbe del vento, il livello che mostrano e i colori della corrente a getto. Quando la mappa dal vivo mostra la sovrapposizione **SIGMET**, la legenda elenca anche i colori di ogni fenomeno.

**Visualizzazione**

- **Tutte le tracce**: mostra il percorso recente di ogni aeromobile.
- **Prevedi la rotta**: disegna una linea punteggiata dall’aeromobile selezionato verso la sua destinazione, dove sono andati i voli precedenti con questo nominativo, altrimenti diretta all’aeroporto di destinazione. Compare solo mentre l’aeromobile è in volo e va in quella direzione, e non nella cronologia. Può essere errata. Fa parte del piano Pro, vedi [Gratuito e Pro](/it/getting-started#free-and-pro). Nel piano gratuito appare bloccata e mostra **PRO**. Toccala per aprire la schermata dell’upgrade.
- **Evidenzia militari**: contrassegna gli aeromobili militari con un badge.
- **Evidenzia osservati**: contrassegna con un badge gli aeromobili che corrispondono alle tue osservazioni e delinea le aree che osservi con le loro etichette.

**Etichette**

- **Nominativo** (o il codice hex quando l’aeromobile non ne trasmette uno), **Tipo di aeromobile**, **Altitudine**, **Velocità**, **Bandiera del paese**, **Registrazione** e **Compagnia aerea** scelgono cosa mostrano le etichette. Ognuno si attiva o disattiva per conto suo; in una nuova installazione sono tutti disattivati all’inizio.
- **Bandiera del paese**, **Registrazione** e **Compagnia aerea** fanno parte del piano Pro. Vedi [Gratuito e Pro](/it/getting-started#free-and-pro). Quando l’app ha caricato il tuo accesso attuale, queste opzioni appaiono bloccate nel piano gratuito. Toccane una per aprire la schermata del piano.
- La bandiera del paese in cui è registrato l’aeromobile va prima della prima riga dell’etichetta. Gli aeromobili senza un indirizzo ICAO assegnato non hanno bandiera. Il nome della compagnia aerea ha una riga propria sotto il nominativo, abbreviato se è lungo, e solo i voli delle compagnie aeree ce l’hanno. La registrazione va sulla riga del tipo di aeromobile, come "A320 D-AIUA".
- Con tutti disattivati la mappa non mostra etichette degli aeromobili, e un aeromobile toccato mostra comunque il suo nominativo. Le etichette delle aree che osservi seguono **Evidenzia osservati**.

**Sovrapposizioni**

- Le sovrapposizioni mostrano informazioni meteo e sullo spazio aereo sopra la mappa, come **Radar pioggia** e **Spazio aereo**. La sezione elenca le sovrapposizioni offerte al momento, e non sono disponibili ovunque. Alcune sovrapposizioni fanno parte del piano Pro. Se una sovrapposizione mostra **PRO**, toccandola si apre la schermata dell’upgrade. Vedi [Gratuito e Pro](/it/getting-started#free-and-pro).
- **Vento**: barbe del vento il cui livello segue lo zoom: FL340 con la mappa rimpicciolita, FL180 e FL100 sopra un paese o una regione, **Suolo** a livello di città. Una piccola etichetta in alto a sinistra sulla mappa, dove compaiono i crediti della mappa, indica il livello, per esempio "Vento FL340". Con la mappa rimpicciolita, un’ombreggiatura colorata mostra la corrente a getto, la fascia dei venti più forti a FL340. Il vento è una previsione, e **Legenda della mappa** mostra l’ora a cui si riferisce. Non usarla per la navigazione.
- **SIGMET**: avvisi meteo ufficiali per l’aviazione, emessi in tutto il mondo dai servizi meteorologici nazionali. Segnano aree di temporali, turbolenza, ghiacciamento, cenere vulcanica e altri fenomeni pericolosi, colorate in base al fenomeno, e **Legenda della mappa** indica i colori. Con la mappa ingrandita su una regione, un’etichetta indica il fenomeno e i livelli di volo, a volte con un qualificatore, per esempio "EMBD TS FL480" per temporali inglobati fino a FL480. Ogni avviso vale per alcune ore. I SIGMET fanno parte del piano Pro. Non usarli per la navigazione.
- **Opacità radar pioggia** in **Impostazioni** › **Mappa** regola quanto il radar pioggia copre la mappa, e un’anteprima mostra il risultato.

**Selezione**

- **Selezione multipla**: toccando gli aeromobili li fissi invece di aprirne i dettagli. Puoi fissare fino a 100 aeromobili. Tocca il chip "fissati" per rimuoverli.

In fondo, **Apri su airplanes.live** apre la stessa vista su globe.airplanes.live nel browser, e **Reimposta mappa** rimuove gli aeromobili fissati e la selezione e riduce lo zoom al mondo intero.

**Filtri nella lista aeromobili**

- **Militare**: nasconde gli aeromobili non militari. Gli aeromobili selezionati e fissati restano visibili.
- **Categoria**: un menu con **Aerei**, **Elicotteri**, **Alianti**, **Aerostati**, **Droni**, **Veicoli di terra** e **Sconosciuti**; la mappa mostra solo i tipi scelti. **Tutte le categorie** disattiva questo filtro. Gli aeromobili selezionati e fissati restano visibili.
- **Selezionati e fissati**: nasconde tutti gli altri aeromobili. Seleziona o fissa prima degli aeromobili.

Ogni filtro attivo compare come chip sulla mappa; tocca il chip per disattivare il filtro. Quando nessun aeromobile corrisponde, **Cancella filtri** nella lista li disattiva tutti. **Militare** e **Categoria** restano impostati al riavvio dell’app; il filtro di testo e **Osservati** si azzerano.

Lo stile di base della mappa si imposta in **Impostazioni** › **Mappa** › **Stile mappa**. **Automatico (chiaro o scuro)** segue il tema dell’app. Gli altri stili fanno parte del piano Pro. Vedi [Gratuito e Pro](/it/getting-started#free-and-pro).

## Cronologia
{: #history }

**Cronologia** riproduce dove ha volato un aeromobile negli ultimi 7 giorni. Scorri i giorni con **Giorno precedente** e **Giorno successivo**, trascina il cursore **Ora del giorno**, oppure tocca **Riproduci** e scegli una velocità di riproduzione.

Con aeromobili fissati, il pulsante dell’aeromobile selezionato mostra **Cronologia +N fissati** e riproduce gli aeromobili fissati insieme a esso. Senza selezione, **Cronologia dei N fissati** sulla mappa riproduce solo quelli fissati. L’aeromobile selezionato parte evidenziato. Tocca un altro aeromobile per evidenziarlo al suo posto, oppure tocca la mappa per togliere l’evidenziazione. L’aeromobile evidenziato mostra la sua traccia per tutto il giorno, o per il volo mostrato da **Statistiche** (vedi sotto), con la parte non ancora volata attenuata. Gli altri aeromobili mostrano solo gli ultimi 20 minuti della loro traccia. In una riproduzione con più aeromobili, tocca ⋮ (**Altre opzioni di riproduzione**) accanto a **Segui** e attiva **Tutto il giorno** per vedere tutte le tracce per tutto il giorno. Senza evidenziazione ogni traccia mostra i suoi colori dell’altitudine; con un aeromobile evidenziato, le altre tracce diventano grigie. La cronologia aperta da un avviso o da un’ora di un’osservazione di aeromobile mostra solo quell’aeromobile.

La cronologia si carica ora per ora. Le parti del giorno ancora in caricamento appaiono con un tratteggio obliquo sulla linea del tempo, e se il caricamento non riesce compare un pulsante per riprovare. Con moltissimi aeromobili le tracce vengono semplificate e sotto la barra della data compare un chip **Tracce semplificate**. Tocca un chip per vedere cosa significa.

Con un aeromobile evidenziato, **Statistiche** nel menu ⋮ mostra nei suoi dettagli i grafici della sua altitudine e velocità lungo il volo al momento riprodotto, e la linea del tempo attenua il resto del giorno. I voli sono quelli che **Voli recenti** e **Tutti i voli** elencano per l’aeromobile. I grafici coprono tutto il volo con qualche minuto prima e dopo, anche oltre la mezzanotte, dove l’asse del tempo mostra la data. Tocca o trascina un grafico per spostare la riproduzione, anche alla data precedente o successiva; le interruzioni nella ricezione spezzano le linee e le altitudini sconosciute appaiono con un tratteggio obliquo. **Riproduci** prosegue nella data successiva finché il volo continua. Scorri i dettagli verso l’alto per **Questo volo**: **Decollo**, **Atterraggio**, **Tempo di volo**, **Distanza percorsa**, **Quota max.** e **Velocità max.** Un decollo o un atterraggio non visto mostra "Non visto", un decollo precedente alla cronologia conservata "Cronologia precedente non conservata" e l’atterraggio di un volo ancora in aria "In volo". **Tempo di volo** compare solo se sono stati visti entrambi. **Distanza percorsa**, **Quota max.** e **Velocità max.** compaiono quando le posizioni del volo sono state caricate, e le parti non ancora caricate appaiono con un tratteggio obliquo sui grafici. Finché l’elenco dei voli non è disponibile, **Statistiche** indica "I voli non sono ancora pronti" o "Impossibile caricare i voli", e il pulsante per riprovare lo richiede di nuovo. La riproduzione dell’area di un’osservazione per posizione non ha **Statistiche**.

Per riprodurre tutti gli aeromobili nell’area di un’osservazione per posizione, vedi [Dettagli dell’osservazione](/it/watchlist#details).

La cronologia fa parte del piano Pro. Vedi [Gratuito e Pro](/it/getting-started#free-and-pro).

## Osservare un’area
{: #watch-area }

Tieni premuto sulla mappa per osservare l’area intorno a quel punto. L’app apre **Osserva quest’area** con la posizione già inserita. Con **Evidenzia osservati** attivo, ogni area che osservi mostra la sua etichetta accanto al punto al suo centro, sotto se c’è spazio. Tocca il punto o l’etichetta per aprire i dettagli dell’osservazione, oppure tieni premuto il punto per modificare l’area. Se il punto si trova su un aeroporto, toccarlo apre l’aeroporto; tocca l’etichetta per aprire l’osservazione. Le osservazioni per posizione fanno parte del piano Pro. Vedi [Lista di osservazione e avvisi](/it/watchlist#location).

## Vista AR
{: #ar-view }

La vista AR mostra l’immagine della fotocamera con le etichette degli aeromobili in quella direzione. Ha bisogno dell’accesso alla fotocamera per mostrare il cielo e dell’accesso alla posizione per trovare gli aeromobili vicino a te. Tocca un’etichetta per aprire quell’aeromobile sulla mappa.

Usa il cursore della distanza per scegliere quanto lontano guardare, da 1 a 50 NM. Pro consente una distanza maggiore rispetto al piano gratuito.

Se le etichette sono nella direzione sbagliata, la bussola va calibrata: tocca **Aiuto** nella vista AR e muovi il telefono disegnando un 8. Vedi [Le etichette AR puntano nella direzione sbagliata](/it/faq#ar-calibration).
