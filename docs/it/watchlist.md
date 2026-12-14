---
title: Lista di osservazione e avvisi
description: "Osserva aeromobili, voli, codici squawk e aree, e ricevi una notifica quando compaiono."
permalink: /it/watchlist
translation_key: watchlist
lang: it
source_hash: 26c93039e7a29140
---
# Lista di osservazione e avvisi
{: #watchlist }

Un’osservazione tiene d’occhio qualcosa per te: un aeromobile, un volo, un codice squawk o un’area. La lista di osservazione del server controlla le tue osservazioni, e la scheda **Osservati** mostra ciascuna con ciò che ha trovato l’ultimo controllo. Attiva la notifica di un’osservazione e l’app ti avvisa quando compare.

## Aggiungere un’osservazione
{: #add }

<a class="guide-shot" href="/assets/images/watchlist/add-watch.webp"><img src="/assets/images/watchlist/add-watch.webp" width="540" height="1200" loading="lazy" alt="La finestra per aggiungere un’osservazione, con i quattro tipi"></a>

Tocca il pulsante **+** nella scheda Osservati e scegli un tipo:

- **Aeromobile (codice hex)**: un aeromobile tramite il suo codice hex, l’indirizzo ICAO a 24 bit come `3C6589`. Puoi anche toccare **Aggiungi a lista di osservazione** nei dettagli di un aeromobile sulla mappa.
- **Volo (nominativo)**: un volo tramite il nominativo che trasmette, come `DLH400`.
- **Codice transponder (SQUAWK)**: qualsiasi aeromobile che trasmette un codice squawk, come `7700` per le emergenze.
- **Posizione (raggio)**: aeromobili vicino a un luogo, vedi sotto.

Ogni osservazione può avere una nota, così ricordi perché l’hai aggiunta.

Le osservazioni di squawk e di posizione fanno parte del piano Pro. Vedi [Gratuito e Pro](/it/getting-started#free-and-pro).

### Osservazioni per posizione
{: #location }

Un’osservazione per posizione conta gli aeromobili entro un raggio intorno a un punto. Inserisci delle coordinate o il nome di un luogo e tocca **Risolvi**, oppure tocca **Usa la mia posizione**. Poi dalle un’etichetta e scegli il raggio. Il raggio minimo è 2 km; quanto può essere grande dipende dal tuo piano.

Per contare solo gli aeromobili a certe altitudini, compila **Min.**, **Max.** o entrambi sotto **Altitudine**. Un campo lasciato vuoto mostra "Nessun limite" e non ne pone. Le altitudini vanno da 0 a 60.000 ft e usano le tue **Unità aeromobili**: metri con Metrico, piedi altrimenti.

Puoi anche tenere premuto sulla mappa per osservare l’area intorno a quel punto. Con **Evidenzia osservati** attivo, la mappa mostra l’area di ogni osservazione per posizione con la sua etichetta: tocca il punto al suo centro o l’etichetta per aprire i dettagli dell’osservazione, oppure tieni premuto il punto per modificare l’area. Se il punto si trova su un aeroporto, toccarlo apre l’aeroporto; tocca l’etichetta per aprire l’osservazione. Se in seguito cambi l’area o l’intervallo di altitudine, ad esempio con **Modifica** nella sezione **Area** dei dettagli dell’osservazione, gli ultimi 7 giorni vengono ricalcolati e la cronologia più vecchia viene eliminata. Mentre l’app attende la nuova cronologia, **Attività, ultimi 7 giorni** mostra "Ricalcolo degli ultimi 7 giorni…".

## Ricevere notifiche
{: #notifications }

Le notifiche sono disattivate per una nuova osservazione. Apri l’osservazione e tocca **Notifica: disattiva** per passare a **Notifica: attiva**.

Ricevi una notifica quando un’osservazione passa da niente a qualcosa: viene avvistato un aeromobile, un nominativo è in volo, viene trasmesso un codice squawk o compaiono aeromobili nella tua area. La notifica si ripete solo se nel frattempo l’osservazione non ha visto nulla. Se qualcosa corrisponde già al primissimo controllo dell’osservazione, quella prima corrispondenza resta silenziosa.

Un avviso mostra tipo, registrazione, altitudine e velocità dell’aeromobile quando sono noti, e una foto con il nome del fotografo quando c’è. Se l’avviso identifica un aeromobile, tocca l’avviso per visualizzare quell’aeromobile sulla mappa.

Quando arrivano molti avvisi insieme, l’app ne mostra alcuni e riassume gli altri come "Avvisi di osservazione persi". Tocca il riepilogo per aprire la Lista di osservazione.

Gli avvisi usano il gruppo di canali di notifica "Avvisi lista di osservazione", con un canale per tipo di osservazione: "Avvisi aeromobile", "Avvisi nominativo", "Avvisi posizione" e "Avvisi squawk". Il riepilogo usa il canale "Avvisi persi". Android deve consentire le notifiche dell’app. Vedi [Non ricevo avvisi](/it/faq#no-alerts).

## Ogni quanto si sincronizza l’app
{: #interval }

È il server a controllare le tue osservazioni, non l’app. L’app scarica i risultati in background, quando ha una connessione di rete, ed è allora che arrivano i tuoi avvisi. Imposta la frequenza in **Impostazioni** › **Generale** › **Sincronizzazione in background**:

- **Veloce**: circa ogni 15 minuti. Consuma più batteria. Solo con Pro.
- **Bilanciata**: circa ogni ora.
- **Lenta**: circa ogni 6 ore. Risparmia batteria, ma gli avvisi arrivano in ritardo.

Finché non scegli un livello, Pro usa **Veloce** e il piano gratuito **Bilanciata**.

L’app si sincronizza anche quando apri la Lista di osservazione e l’ultima sincronizzazione risale a più di 15 minuti prima. Trascina verso il basso l’elenco per sincronizzare subito.

Un’osservazione che il server non ha ancora preso in carico mostra "In attesa del server". Se la lista di osservazione del server non è disponibile, la Lista di osservazione mostra "Le osservazioni non sono monitorate al momento". Il monitoraggio riprende appena l’app raggiunge il server.

## Dettagli dell’osservazione
{: #details }

Tocca un’osservazione per vedere:

- **Aeromobili corrispondenti**: ciò che ha trovato l’ultimo controllo. Toccane uno per vederne i dettagli.
- **Attività, ultimi 7 giorni**: una griglia oraria di quando l’osservazione ha visto qualcosa.
- **Picco di aeromobili all’ora, 30 giorni**: per le osservazioni di squawk e di posizione, una colonna al giorno con il numero massimo di aeromobili contati dal server in un’ora di quel giorno. Sopra il grafico compare l’ora più trafficata dei 30 giorni.
- **Area**: per le osservazioni per posizione, centro, raggio e intervallo di altitudine. Tocca **Modifica** per cambiarli.

Per un’osservazione per posizione, tocca un’ora in **Attività, ultimi 7 giorni**, poi **Mappa** nella scheda dell’ora. La mappa si apre in pausa a quell’ora e riproduce tutti gli aeromobili che hanno volato dentro il cerchio dell’osservazione. Passa agli altri giorni degli ultimi 7 giorni con **Giorno precedente** e **Giorno successivo**. Un chip **Solo aeromobili in volo** sotto la barra della data ricorda che gli aeromobili parcheggiati nell’area non vengono riprodotti. Tocca un aeromobile per evidenziarlo, poi **Volo completo** mostra tutto il suo volo, anche fuori dal cerchio. Indietro torna alla riproduzione dell’area allo stesso momento. Tranne l’aeromobile evidenziato, ogni aeromobile mostra solo gli ultimi 20 minuti della sua traccia. **Tutto il giorno** nel menu ⋮ (**Altre opzioni di riproduzione**) carica il resto del giorno e mostra tutte le tracce per tutto il giorno. La riproduzione dell’area fa parte del piano Pro. Vedi [Gratuito e Pro](/it/getting-started#free-and-pro).

Il menu **Altro** contiene **Modifica nota**, **Modifica area** per le osservazioni per posizione, ed **Elimina osservazione**.

## Limiti
{: #limits }

Il piano gratuito controlla un numero limitato di osservazioni, indicato come "X di Y osservazioni gratuite usate". Le osservazioni oltre il limite restano nella lista come "Non controllata, oltre il limite". Vengono controllate le prime osservazioni che hai aggiunto. Pro le controlla tutte.
