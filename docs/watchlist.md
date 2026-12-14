---
title: Watchlist & alerts
description: "Watch aircraft, flights, squawk codes and areas, and get a notification when they show up."
permalink: /watchlist
translation_key: watchlist
lang: en
---
# Watchlist & alerts
{: #watchlist }

A watch keeps an eye on something for you: one aircraft, a flight, a squawk code or an area. The server's watch list checks your watches, and the **Watchlist** tab shows each one with what the last check found. Turn on a watch's notification and the app tells you when it shows up.

## Add a watch
{: #add }

<a class="guide-shot" href="/assets/images/watchlist/add-watch.webp"><img src="/assets/images/watchlist/add-watch.webp" width="540" height="1200" loading="lazy" alt="The dialog for adding a watch, with the four watch types"></a>

Tap the **+** button on the Watchlist tab and choose a type:

- **Aircraft (hex code)**: one aircraft by its hex code, the ICAO 24-bit address like `3C6589`. You can also tap **Add to watchlist** in an aircraft's details on the map.
- **Flight (callsign)**: a flight by the callsign it broadcasts, like `DLH400`.
- **Transponder code (SQUAWK)**: any aircraft transmitting a squawk code, like `7700` for emergencies.
- **Location (radius)**: aircraft near a place, see below.

Each watch can have a note, so you remember why you added it.

Squawk and location watches are part of the Pro tier. See [Free and Pro](/getting-started#free-and-pro).

### Location watches
{: #location }

A location watch counts the aircraft within a radius around a point. Enter coordinates or a place name and tap **Resolve**, or tap **Use my location**. Then give it a label and pick the radius. The smallest radius is 2 km; how large it can be depends on your plan.

To count only aircraft at certain altitudes, fill in **Min**, **Max** or both under **Altitude**. A field left empty shows "No limit" and sets none. Altitudes go from 0 to 60,000 ft and use your **Aircraft units**: meters with Metric, feet otherwise.

You can also long-press the map to watch the area around that spot. With **Highlight watched** on, the map shows each location watch's area with its label: tap the dot at its center or the label to open the watch's details, or long-press the dot to change the area. Where the dot sits on an airport, tapping it opens the airport; tap the label for the watch. Changing the area or the altitude range later, for example with **Edit** in the **Area** section of the watch's details, recalculates the last 7 days and drops older history. While the app waits for the new history, **Activity, last 7 days** shows "Recalculating the last 7 days…".

## Get notified
{: #notifications }

Notifications are off for a new watch. Open the watch and tap **Notify: off** to switch it to **Notify: on**.

You get a notification when a watch goes from nothing to something: an aircraft is spotted, a callsign is airborne, a squawk code is being transmitted, or aircraft show up in your area. The notification repeats only after the watch has seen nothing in between. If something already matches when the watch is checked for the very first time, that first match stays quiet.

An alert shows the aircraft's type, registration, altitude and speed when they are known, and a photo with its photographer when there is one. If the alert identifies an aircraft, tap it to open the map on that aircraft.

When many alerts come in at once, the app shows a few and sums up the rest as "Missed watchlist alerts". Tap the summary to open the Watchlist.

Alerts use the "Watchlist alerts" notification channel group, with one channel per watch type: "Aircraft alerts", "Callsign alerts", "Location alerts" and "Squawk alerts". The summary uses the "Missed alerts" channel. Android must allow notifications for the app. See [I don't get alerts](/faq#no-alerts).

## How often the app syncs
{: #interval }

The server checks your watches, not the app. The app fetches the results in the background when it has a network connection, and that is when your alerts arrive. Set how often in **Settings** › **General** › **Background sync**:

- **Fast**: about every 15 minutes. Uses more battery. Pro only.
- **Balanced**: about every hour.
- **Slow**: about every 6 hours. Saves battery, but alerts arrive late.

Until you pick one, Pro uses **Fast** and Free uses **Balanced**.

The app also syncs when you open the Watchlist and the last sync is more than 15 minutes old. Pull down on the list to sync right away.

A watch the server hasn't taken on yet shows "Waiting for server". If the server's watch list isn't available, the Watchlist shows "Watches are not monitored right now". Monitoring resumes once the app reaches the server.

## Watch details
{: #details }

Tap a watch to see:

- **Matching aircraft**: what the last check found. Tap one to see its details.
- **Activity, last 7 days**: an hourly grid of when the watch saw something.
- **Peak aircraft per hour, 30 days**: for squawk and location watches, one column per day with the most aircraft the server counted in any hour of that day. The busiest hour of the 30 days is shown above the chart.
- **Area**: for location watches, the center, radius and altitude range. Tap **Edit** to change them.

For a location watch, tap an hour in **Activity, last 7 days**, then **Map** in the hour card. The map opens paused at that hour and replays every aircraft that flew inside the watch's circle. **Previous day** and **Next day** step to the other days of the past 7 days. An **Airborne aircraft only** chip below the date bar reminds you that aircraft parked in the area aren't replayed. Tap an aircraft to highlight it, then **Full flight** shows its whole flight, also outside the circle. Back returns to the area replay at the same time. Apart from the highlighted aircraft, each aircraft shows only the last 20 minutes of its trail. **Whole day** in the ⋮ menu (**More replay options**) loads the rest of the day and shows every trail over the whole day. The area replay is part of the Pro tier. See [Free and Pro](/getting-started#free-and-pro).

The **More** menu has **Edit note**, **Edit area** for location watches, and **Delete watch**.

## Limits
{: #limits }

The free tier checks a limited number of watches, shown as "X of Y free watches used". Watches over the limit stay in your list as "Not checked, over your limit". The first watches you added are the ones that get checked. Pro checks all of them.
