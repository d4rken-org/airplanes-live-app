---
title: Primi passi
description: "Installa l’app airplanes.live, impara a muoverti tra le sue schede e scopri cosa significano Gratuito e Pro."
permalink: /it/getting-started
translation_key: getting-started
lang: it
source_hash: d52bdc143d372d80
---
# Primi passi
{: #getting-started }

L’app ufficiale di airplanes.live mostra il traffico aereo in tempo reale di [airplanes.live](https://airplanes.live), una community di persone che ricevono i segnali degli aeromobili (ADS-B e MLAT) con le proprie antenne e li condividono. Funziona su Android 8.0 e versioni successive.

## Installazione
{: #install }

Scarica l’APK dalle [release su GitHub](https://github.com/d4rken-org/airplanes-live-app/releases/latest) oppure installala da [IzzyOnDroid](https://apt.izzysoft.de/packages/eu.darken.apl/) con un client F-Droid.

Le build di GitHub possono cercare da sole le nuove versioni. Attiva **Controllo aggiornamenti** durante la configurazione o più tardi in **Impostazioni** › **Generale**. È disattivato per impostazione predefinita.

## Primo avvio
{: #first-launch }

L’app si apre con tre brevi pagine: cos’è airplanes.live, come funzionano Gratuito e Pro, e il riepilogo sulla privacy. Quando accetti, l’app registra questa installazione sul server dello sviluppatore con un ID casuale e gli invia ciò che chiedi, come l’area della mappa che guardi, le tue ricerche, osservazioni e ricevitori, e la tua posizione quando una funzione ne ha bisogno. Ha bisogno dell’accesso a internet. Tocca **Accetta** per continuare. Puoi leggere l’[informativa sulla privacy](/privacy) completa in qualsiasi momento da **Impostazioni** › **Informativa sulla privacy**.

## Orientarsi nell’app
{: #tabs }

La barra in basso passa tra:

- **Mappa**: aeromobili in tempo reale intorno a te o in qualsiasi parte del mondo. Vedi [Mappa](/it/map).
- **Ricerca**: trova aeromobili per nominativo, immatricolazione, codice hex, tipo o squawk. Vedi [Ricerca](/it/search).
- **Osservati**: aeromobili, voli, codici squawk e aree che osservi, con avvisi facoltativi. Vedi [Lista di osservazione e avvisi](/it/watchlist).
- **Ricevitore**: i ricevitori con cui alimenti airplanes.live. Vedi [Ricevitori](/it/feeders). Se non ne gestisci uno, puoi nascondere questa scheda con **Mostra scheda Ricevitore** in **Impostazioni** › **Ricevitore**. Nasconderla non interrompe il monitoraggio dei ricevitori.

Tocca l’ingranaggio nella barra superiore della scheda Mappa per aprire le **Impostazioni**: tema, unità, stile della mappa, sincronizzazione in background, backup e supporto. Vedi [Impostazioni](#settings).

Una barra rossa con la scritta "Internet non è disponibile." significa che l’app non riesce a raggiungere la rete. Posizioni e risultati di ricerca restano allora all’ultimo stato.

## Gratuito e Pro
{: #free-and-pro }

L’app è gratuita. airplanes.live è gestito dalla community: la sua copertura viene da persone che installano un’antenna e aiutano a pagare l’infrastruttura, quindi l’accesso completo spetta a loro. Nella versione Google Play puoi avere Pro anche con un [abbonamento](#subscribe). Il chip accanto al nome dell’app sulla mappa mostra **GRATUITO** o **PRO**. Toccalo per aprire **Stato del piano**.

Nel piano gratuito valgono alcuni limiti, per esempio una quota giornaliera per le ricerche e i dati della mappa e un numero limitato di osservazioni. L’app ti avvisa quando ne raggiungi uno.

Pro sblocca:

- Risultati di ricerca completi e molte più ricerche e consultazioni al giorno
- Aggiornamenti più rapidi, sulla mappa e per le osservazioni
- Molte più osservazioni, incluse quelle di squawk e di posizione
- Un raggio più ampio per la ricerca nelle vicinanze e la ricerca AR
- Cronologia degli aeromobili
- Modalità, stile e colori del tema, anche personalizzati
- Stili aggiuntivi per la mappa
- Livelli aggiuntivi per la mappa
- Più etichette sulla mappa: bandiera del paese, registrazione e compagnia aerea

### Collega il tuo ricevitore
{: #link-feeder }

Se alimenti airplanes.live, collega il tuo ricevitore e questa installazione passa a Pro:

1. Connetti il telefono alla stessa rete del tuo ricevitore, per esempio il Wi-Fi di casa.
2. Apri **Stato del piano** e tocca **Rileva** per trovare il ricevitore su questa rete, oppure **Inserisci ID** per digitare il suo [ID alimentatore](/it/feeders#feeder-id).
3. Tocca **Collega**.

Il collegamento si fa una sola volta dalla rete del tuo ricevitore. Dopo, Pro funziona ovunque. Il collegamento richiede una connessione IPv4, perché è così che il tuo ricevitore viene riconosciuto. Se il collegamento non riesce con "Questo ricevitore non è su questa rete", controlla che il telefono non sia sui dati mobili o su una VPN.

Il collegamento vale per singola installazione. Dopo aver reinstallato l’app o essere passato a un nuovo telefono, collegalo di nuovo; un [backup](/it/faq#backup) non lo trasferisce.

Non alimenti ancora? **Come alimentare** nella schermata del piano porta alla [guida di configurazione di airplanes.live](https://airplanes.live/get-started/).

### Abbonati
{: #subscribe }

Nella versione Google Play puoi avere Pro anche con un abbonamento mensile. Aiuta a coprire i costi dell’infrastruttura.

1. Apri **Stato del piano**. Il riquadro **Passa a Pro** mostra il prezzo e le condizioni dell’abbonamento, e una prova gratuita quando Google Play te ne offre una.
2. Tocca **Abbonati**, oppure **Prova gratis** quando è offerta una prova, e conferma in Google Play.

Su un altro dispositivo o dopo aver reinstallato l’app, tocca **Ripristina** nello stesso riquadro, con lo stesso account Google in Google Play. **Gestisci** apre Google Play, dove puoi modificare o annullare l’abbonamento.

Un ricevitore collegato e un abbonamento possono essere attivi insieme. Con un ricevitore collegato, questa installazione mantiene Pro anche senza l’abbonamento.

## Impostazioni
{: #settings }

- **Generale**: modalità, stile e colore del tema (Pro), unità per aeromobili e distanze, **Sincronizzazione in background** e il controllo aggiornamenti nelle build di GitHub.
- **Mappa**: **Ripristina ultima vista** e lo **Stile mappa** (Pro, tranne **Automatico (chiaro o scuro)**). In **Aspetto della mappa**, **Dimensione testo mappa**, **Dimensione icone mappa** e **Opacità radar pioggia** modificano la mappa, e un’anteprima mostra il risultato.
- **Ricevitore**: quando il server dell’app monitora i tuoi ricevitori, **Avvisi di problemi** attiva o disattiva le notifiche di problemi del server. **Mostra scheda Ricevitore** mostra o nasconde la scheda Ricevitore.
- **Backup e ripristino**: esporta e importa le tue osservazioni e i tuoi ricevitori. Vedi [Backup](/it/faq#backup).
- **Supporto**: queste guide, il tracker dei problemi, Discord e il **Log di debug**. Vedi [Segnalare problemi](/it/bugs).
