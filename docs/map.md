---
title: Map
description: "Use the live map: aircraft details, labels and filters, following an aircraft, history replay and the AR view."
permalink: /map
translation_key: map
lang: en
---
# Map
{: #map }

The map shows the aircraft airplanes.live currently receives. Zoomed out, the app shows a share of the aircraft in view and says so ("Showing X of Y aircraft. Zoom in to see more."). Zoom in to see all of them.

The buttons along the edge of the map:

- **Map controls**: display and label options, see below.
- **Aircraft list**: a list of the aircraft in view. Filter it by text, to **Watched** aircraft, by **Military**, **Category** and **Selected & pinned**, and sort it by callsign, type, altitude or speed. See the filters below.
- **My location**: moves the map to where you are. The app asks for your approximate location the first time.
- **AR view**: see [AR view](#ar-view). It only appears on devices with the needed motion sensors.
- **Fullscreen**: gives the map the whole screen.

## Aircraft details
{: #aircraft-details }

Tap an aircraft to open its details: route (from and to), registration, hex code, airframe, operator, country, altitude, speed, squawk and more, with a photo from Planespotters.net when one exists. A banner warns about emergency squawk codes 7500, 7600 and 7700. Tap the ⓘ next to a section title, such as **Aircraft** or **Flight Data**, to see what its terms mean.

<a class="guide-shot" href="/assets/images/map/aircraft-details.webp"><img src="/assets/images/map/aircraft-details.webp" width="540" height="1200" loading="lazy" alt="Details of an aircraft on the map, with its flight data and recent trail"></a>

From the details you can:

- **Follow** the aircraft, so the map keeps it in view, until you tap **Stop following**.
- **Add to watchlist**. Switch the new watch to **Notify: on** to get an alert when the aircraft is spotted again. See [Watchlist & alerts](/watchlist).
- Share a link to the aircraft on globe.airplanes.live.
- Open its **History**, see below.

**Recent flights** lists the aircraft's last 3 flights, newest first, and **All flights** opens every flight of the last 7 days, grouped by day. Tap a flight in **Recent flights** or **All flights** to open its **History**. An airborne aircraft's current flight is on top and shows only what was seen: the departure airport only if the take-off was seen, and no destination until the flight ends. A row shows the airport codes of a take-off or landing that was seen, "near" and a code when the aircraft was only seen near that airport, and "?" when no airport is known. When the take-off or landing wasn't seen, **Seen** comes before the times, and the times and duration cover only the part that was seen. "+1" marks a landing on the next day, and **Earlier history not kept** a flight that started before the kept 7 days. Times are in your phone's time zone. The list is part of the Pro tier, see [Free and Pro](/getting-started#free-and-pro). On the free tier the section shows how many flights there were in the last 7 days, locked. Tap it to open the upgrade screen.

## Map controls
{: #map-controls }

<a class="guide-shot" href="/assets/images/map/map-controls.webp"><img src="/assets/images/map/map-controls.webp" width="540" height="1200" loading="lazy" alt="The map controls with display and label options"></a>

**Map legend** at the top explains the map's colours and symbols: the altitude colours, the icon for aircraft of unknown kind, the military and watched badges, the flown path, the predicted path, the dashed line across a stretch without reception, and the areas you watch. When the live map shows the **Wind** overlay, the legend also explains the wind barbs, the level they show and the jet stream colours. When it shows the **SIGMETs** overlay, the legend also lists the hazard colours.

**Display**

- **All tracks**: show the recent path of every aircraft.
- **Predict flight path**: draw a dotted line from the selected aircraft toward its destination, along where earlier flights with this callsign went, else straight to the destination airport. It shows only while the aircraft is in the air and heading that way, and not in history. It can be wrong. Part of the Pro tier, see [Free and Pro](/getting-started#free-and-pro). On the free tier it appears locked and shows **PRO**. Tap it to open the upgrade screen.
- **Highlight military**: mark military aircraft with a badge.
- **Highlight watched**: mark aircraft that match your watches with a badge, and outline the areas you watch with their labels.

**Labels**

- **Callsign** (or the hex code when the aircraft sends none), **Aircraft type**, **Altitude**, **Speed**, **Country flag**, **Registration** and **Airline** choose what the labels show. Each switches on or off on its own; new installs start with all of them off.
- **Country flag**, **Registration** and **Airline** are part of the Pro tier. See [Free and Pro](/getting-started#free-and-pro). Once the app has loaded your current access, these options appear locked on the free tier. Tap one to open the upgrade screen.
- The flag of the country the aircraft is registered in goes before the label's first line. Aircraft without an assigned ICAO address get no flag. The airline's name gets its own line under the callsign, shortened when long, and only airline flights have one. The registration goes on the aircraft type's line, like "A320 D-AIUA".
- With all of them off the map shows no aircraft labels, and a tapped aircraft still shows its callsign. The labels of the areas you watch follow **Highlight watched**.

**Overlays**

- Overlays draw weather and airspace information over the map, such as **Rain radar** and **Airspace**. The section lists the overlays currently offered, and they aren't available everywhere. Some overlays are part of the Pro tier. If an overlay shows **PRO**, tapping it opens the upgrade screen. See [Free and Pro](/getting-started#free-and-pro).
- **Wind**: wind barbs whose level follows the zoom: FL340 zoomed out, FL180 and FL100 over a country or region, **Surface** at city level. A small label at the top left of the map, where the map credits show, names the level, such as "Wind FL340". With the map zoomed out, coloured shading shows the jet stream, the band of the strongest winds at FL340. The wind is a forecast, and **Map legend** shows the time it's for. Don't use it for navigation.
- **SIGMETs**: official weather warnings for aircraft, issued worldwide by national weather offices. They mark areas of thunderstorms, turbulence, icing, volcanic ash and other hazards, coloured by hazard, and **Map legend** names the colours. Zoomed in to a region, a label names the hazard and the flight levels, sometimes with a qualifier, such as "EMBD TS FL480" for embedded thunderstorms up to FL480. Each warning is valid for a few hours. SIGMETs are part of the Pro tier. Don't use them for navigation.
- **Rain radar opacity** in **Settings** › **Map** sets how strongly the rain radar covers the map, and a preview shows the result.

**Selection**

- **Multi-select**: tapping aircraft pins them instead of opening their details. You can pin up to 100 aircraft. Tap the "pinned" chip to clear them.

At the bottom, **Open on airplanes.live** opens the same view on globe.airplanes.live in your browser, and **Reset map** clears pins and selection and zooms out to the whole world.

**Filters in the aircraft list**

- **Military**: hide aircraft that are not military. Selected and pinned aircraft stay visible.
- **Category**: a menu of **Planes**, **Helicopters**, **Gliders**, **Balloons**, **Drones**, **Ground vehicles** and **Unknown**; the map shows only the chosen kinds. **All categories** turns this filter off. Selected and pinned aircraft stay visible.
- **Selected & pinned**: hide all other aircraft. Select or pin aircraft first.

Each active filter shows as a chip on the map; tap the chip to turn the filter off. When no aircraft match, **Clear filters** in the list turns all of them off. **Military** and **Category** stay set when the app restarts; the text filter and **Watched** reset.

The map's base style is set in **Settings** › **Map** › **Map style**. **Automatic (light or dark)** follows the app's theme. The other styles are part of the Pro tier. See [Free and Pro](/getting-started#free-and-pro).

## History
{: #history }

**History** replays where an aircraft flew during the past 7 days. Step through days with **Previous day** and **Next day**, drag the **Time of day** slider, or tap **Play** and pick a playback speed.

With aircraft pinned, the selected aircraft's button reads **History +N pinned** and replays the pinned aircraft along with it. With nothing selected, **History of N pinned** on the map replays just the pinned ones. The selected aircraft starts highlighted. Tap another aircraft to highlight it instead, or tap the map to clear the highlight. The highlighted aircraft shows its trail over the whole day, or over the flight **Stats** shows (see below), with the part not yet flown dimmed. Every other aircraft shows only the last 20 minutes of its trail. In a replay with several aircraft, tap ⋮ (**More replay options**) beside **Follow** and turn on **Whole day** to see every trail over the whole day. With nothing highlighted, every trail shows its altitude colours; with one highlighted, the other trails turn grey. History opened from an alert or an aircraft watch's hour shows only that aircraft.

History loads hour by hour. Parts of the day still loading show hatched on the timeline, and a retry button appears when loading fails. With very many aircraft the trails are simplified and a **Simplified tracks** chip shows below the date bar. Tap a chip to see what it means.

With an aircraft highlighted, **Stats** in the ⋮ menu shows graphs of its altitude and speed over the flight at the replay time in its details, and the timeline dims the rest of the day. The flights are the ones **Recent flights** and **All flights** list for the aircraft. The graphs cover the whole flight with a few minutes either side, past midnight too, where the time axis shows the date. Tap or drag a graph to move the replay, onto the previous or next date too; gaps in reception break the lines, and unknown altitudes show hatched. **Play** carries on into the next date while the flight goes on. Swipe the details up for **This flight**: **Took off**, **Landed**, **Airborne**, **Distance flown**, **Highest** and **Fastest**. A take-off or landing that wasn't seen shows "Not seen", a take-off before the kept history "Earlier history not kept", and the landing of a flight still in the air "In flight". **Airborne** shows only when both were seen. **Distance flown**, **Highest** and **Fastest** show once the flight's positions have loaded, and parts not loaded yet show hatched on the graphs. While the flight list isn't available, **Stats** says "Flights aren't ready yet" or "Couldn't load flights", and the retry button asks again. A location watch's area replay has no **Stats**.

To replay every aircraft in a location watch's area, see [Watch details](/watchlist#details).

History is part of the Pro tier. See [Free and Pro](/getting-started#free-and-pro).

## Watch an area
{: #watch-area }

Long-press the map to watch the area around that spot. The app opens **Watch this area** with the location filled in. With **Highlight watched** on, each area you watch shows its label next to the dot at its center, below it where there is room. Tap the dot or the label to open the watch's details, or long-press the dot to change the area. Where the dot sits on an airport, tapping it opens the airport; tap the label for the watch. Location watches are part of the Pro tier. See [Watchlist & alerts](/watchlist#location).

## AR view
{: #ar-view }

The AR view shows the camera image with labels for the aircraft in that direction. It needs camera access to show the sky and location access to find aircraft near you. Tap a label to open that aircraft on the map.

Use the range slider to choose how far out to look, from 1 to 50 NM. Pro allows a larger range than Free.

If labels sit in the wrong direction, your compass needs calibrating: tap **Help** in the AR view and move your phone in a figure-8. See [The AR labels point the wrong way](/faq#ar-calibration).
