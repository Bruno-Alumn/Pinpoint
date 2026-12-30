<div align="center">

<img src="docs/media/icon.png" width="128" height="128" alt="Pinpoint app icon">

# Pinpoint

**Be anywhere, without the ads.**

Set your Android phone's location to any place, walk it around with a joystick, or send it along a real route by foot, bike, car or bus.

<a href="https://github.com/Bruno-Alumn/Pinpoint/releases/latest"><img src="https://img.shields.io/badge/Download_for_Android-0D6E6E?style=for-the-badge&logo=android&logoColor=white" alt="Download Pinpoint for Android" height="36"></a>

<a href="https://github.com/Bruno-Alumn/Pinpoint/releases/latest"><img src="https://img.shields.io/github/v/release/Bruno-Alumn/Pinpoint?style=flat-square&color=0D6E6E&label=release" alt="Latest release"></a>
<img src="https://img.shields.io/badge/Android-8.0%2B-1f2937?style=flat-square&logo=android&logoColor=white" alt="Android 8.0 or later">
<a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-0D6E6E?style=flat-square" alt="GPL-3.0 license"></a>

[Features](#features) · [Install](#install) · [Using Pinpoint](#using-pinpoint) · [Troubleshooting](#troubleshooting) · [Privacy](#privacy) · [Contribute](#contribute)

</div>

---

Pinpoint is a mock location app for testing, demos and privacy. Search for a
place or paste a map link, tap **Teleport here**, and every app on the phone
sees you there. Ask for directions and it makes the whole journey for you, down
to the wait at the bus stop. Set up a routine and it lives the whole day. There are no ads, no accounts and no API keys.

<div align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/media/home-dark.png">
    <img src="docs/media/home-light.png" width="340" alt="Pinpoint showing directions across San Sebastian: a start and a destination at the top, the suggested route drawn on the map, and a panel with Drive, Transit, Walk and Cycle above the suggestions and a Start button.">
  </picture>
</div>

## Features

**Go to a place**

- Search by name or address, tap **Paste** for copied coordinates or links, or share a place from Google Maps directly to Pinpoint.
- See your real location as a blue dot, unmistakably separated from the orange mock signal and teal planning routes.
- Switch between a clean light or dark map, satellite and terrain. Pre-cache any visible map area for offline use right from the **Layers** sheet (with Overview, Streets, or Maximum detail and live progress) and manage cache limits and saved offline areas in **Settings › Storage & Offline Maps**.
- Organize favorites with tags, see them right on the map as tappable star pins with proximity clustering and tag filtering in the **Layers** sheet, filter Library tabs instantly (by name, tag, or coordinates), search saved places offline, and control sessions from a Quick Settings tile or the resizable **Pinpoint Quick Control** home-screen widget (one-tap teleport to your last place or favorites, plus live Pause/Resume/Stop).
- Back up and restore your favorites, saved routes, routines, and settings as a portable JSON file in **Settings › Backup**, with safe merge or replace preview and one-tap undo.

**Get there like a person would**

- Suggested routes for driving, public transport, walking and cycling, with alternatives where they exist—and multi-stop support to add, reorder, or reverse intermediate stops along the way.
- Drives follow the speed of each road, slow for corners and wait at some junctions.
- Public transport follows real timetables: walk to the stop, wait, ride line by line, pause at every stop on the way.
- **Linger** wanders naturally either inside the OpenStreetMap building you picked (with realistic indoor GPS drift) or outdoors within a custom circular area (`15 m` to `1 km`, 100% offline) with live radius & pace controls (**Calm**, **Natural**, **Active**) and a live map zone ring.
- Or hold any steady speed from 1 to 200 km/h.

**Draw your own way**

- Tap to add stops, drag to move them, and snap them to roads and paths.
- Play once, loop or ping-pong, scrub to any point along the route with a live map preview, inspect interactive elevation and speed profile charts, and see the distance, time left and arrival clock (ETA).
- Import GPX, KML and GeoJSON, and export GPX, including recorded or fetched terrain elevation.

**Let it run by itself**

- Routines chain places together: start at home, take the bus at 08:30, stay at work until 17:30, drive back—with starter templates that auto-fill matching favorites and tags, one-tap routine duplication, and an offline dry-run timeline preview that checks arrival times and schedule conflicts ahead of time.
- Run a routine with a tap, or on the days and at the time you choose, also with the app closed.
- Send commands from Tasker, MacroDroid or a computer over adb.

**Steer by hand**

- A themed joystick floats over other apps, with customizable speed presets (`0.5` to `200 km/h`), one-tap preset switching, a hold-to-repeat fine `−` / `+` speed stepper, and an expanded low-speed slider.
- Lock the direction to keep moving, or shrink the stick to a dot at the edge.
- Adapts to unfolded foldables and tablets with floating controls beside the live map, and keeps them clear of a half-open hinge.
- Built-in GitHub Releases updater checks once a day (optional) and downloads signed APKs directly for Android's installer.

## Install

1. Download `Pinpoint-<version>.apk` from the
   [latest release](https://github.com/Bruno-Alumn/Pinpoint/releases/latest).
2. Open the APK and allow your browser or file manager to install apps when Android asks.
3. Open **Pinpoint** and tap **Open Developer Options**, then choose Pinpoint under **Select mock location app**.

Pinpoint runs on Android 8.0 or later and needs no root.

> **A note about signing:** Releases are signed with one private release key, so updates install in place and keep your places and routes. Android warns about apps from outside a store the first time you install one.

## Using Pinpoint

1. **Turn on Developer options.** In Android's **Settings › About phone**, tap **Build number** seven times. You only do this once.
2. **Pick a place.** Search, or tap the map.
3. **Tap Teleport here.** Pinpoint keeps your location there, also with the screen off, until you tap **Stop**.

| Action | What it does |
|:--|:--|
| Tap **Directions** on a pin, from the map center, or in **Route** | Suggests ways to get there by car, public transport, foot or bike |
| Tap **Start** on a suggestion | Sets off right away at a realistic pace |
| Toggle **Linger on arrival** in Directions or route options | Wanders around the building where the route ends |
| Tap **Customize** on a suggestion | Opens it as a route, to change its pace, save it or export it |
| Tap **Linger** on a pin or map center | Wanders inside the building or within your custom Area radius; expand the live bar to switch modes, resize, or adjust pace |
| Open **Library › Routines › New** | Puts together a routine on a step-by-step timeline |
| Tap the map in **Route** | Adds a stop. Tap a stop to select it, or drag it to move it |
| Tap **Add here** in **Route** | Adds where you are now as a stop. **Directions** can start or end there too |
| Tap the gamepad button | Shows or hides the floating joystick |
| Tap the lock on the joystick | Keeps moving in the same direction |
| Tap **Pause** on a pin | Gives apps your real location until you resume |
| Tap **Pause** on a route | Stands still where you are |

Accuracy, altitude, small natural movements and update intervals are in **Settings**.

## Troubleshooting

<details>
<summary><strong>An app still shows my real location</strong></summary>

Close that app fully and open it again, since many keep the last position for a while. Also check that Pinpoint is still chosen under **Developer options › Select mock location app**. Some apps check whether a location is mocked and refuse it. Pinpoint does not hide that from them.
</details>

<details>
<summary><strong>My location stays wrong after stopping</strong></summary>

Android hands out the last known position until a new one arrives. Go near a window or outdoors for a moment, or open a map app to ask for a fresh fix. If you chose another mock location app while Pinpoint was running, choose Pinpoint again once so it can clean up after itself.
</details>

<details>
<summary><strong>The movement stops when the screen is off</strong></summary>

Some phones pause background apps. Open Android's **Settings › Apps › Pinpoint › Battery** and choose **Unrestricted**.
</details>

<details>
<summary><strong>It says "Lingering nearby" instead of inside</strong></summary>

There is no building on OpenStreetMap within 30 m of that spot, or the server with the outlines did not answer. In the second case Pinpoint stays close by, tries again for a few minutes, and goes inside once it knows the walls.
</details>

<details>
<summary><strong>A routine did not start on time</strong></summary>

Check that Pinpoint is still the mock location app. If it is, open Android's **Settings › Apps › Pinpoint › Battery** and choose **Unrestricted**, since some phones hold back alarms. A start that was due while the phone was off is skipped.
</details>

<details>
<summary><strong>No public transport is suggested</strong></summary>

Suggestions depend on the agency publishing an open timetable, and on something running at this hour. [Transitous](https://transitous.org/sources/) lists what is covered. Over short distances walking is often quicker, and then no ride is offered.
</details>

<details>
<summary><strong>The driving time is shorter than in Google Maps</strong></summary>

Pinpoint knows the usual speed of each road and adds waits at some junctions, but it has no live traffic.
</details>

## Privacy

Pinpoint has no accounts, analytics, ads or tracking, and there is no Pinpoint
server. Favorites, routes, routines and history stay on your phone.

To show maps and find places it talks to these public services, which see your
IP address and the area, search or route you asked for:

| Service | Used for |
|:--|:--|
| OpenFreeMap, OpenTopoMap, Esri | Map tiles for the layer you are looking at |
| Nominatim | Search, and the name of a place you tap or choose |
| OSRM, FOSSGIS | Routes for driving, walking and cycling |
| Transitous | Public transport journeys, only when you choose **Transit** or a routine uses it |
| Overpass (overpass-api.de, private.coffee) | The outline of a building you linger in |
| Terrain Tiles on AWS | Ground height, while automatic altitude is on |
| Google | Only to open a shortened Google Maps link that you share |
| GitHub | Checks for newer releases once a day (toggleable in Settings) and downloads the APK when you tap Update |

### Permissions

| Permission | Why it's needed |
|:--|:--|
| **Mock location** (`ACCESS_MOCK_LOCATION`) | Lets you choose Pinpoint in Developer options. Nothing is mocked until you do. |
| **Notifications** (`POST_NOTIFICATIONS`) | Shows what is being mocked, with **Pause** and **Stop**. |
| **Display over other apps** (`SYSTEM_ALERT_WINDOW`, optional) | Floats the joystick. Asked for when you first open it. |
| **Location** (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`, optional) | Shows your real location as a blue dot while Pinpoint is on screen. Only asked when you tap **My location** or choose your current location in a route. It is not stored or sent unless you choose it as part of a route or routine, but the map tiles for the area you look at are requested. |
| **Foreground service, stay awake** (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `WAKE_LOCK`) | Keeps the location in place, and moving, with the screen off. |
| **Alarms, run at startup** (`USE_EXACT_ALARM`, `SCHEDULE_EXACT_ALARM`, `RECEIVE_BOOT_COMPLETED`) | Starts scheduled routines on time, and sets them again after a restart. |
| **Internet** (`INTERNET`) | Maps, search, routes and update checks from the services above. |
| **Install packages** (`REQUEST_INSTALL_PACKAGES`, optional) | Hands a downloaded GitHub release APK to Android's installer when you choose to update in-app. |

## Contribute

- **Found something broken?** [Open an issue](https://github.com/Bruno-Alumn/Pinpoint/issues/new) with your phone model, Android version and what happened.
- **Want to help?** Fork the repository, run the unit tests, and open a pull request against `main`. Say what you changed and what you tested it on.

Much of Pinpoint was built with AI coding agents, then compiled, tested and
exercised on an Android emulator before merging.

<details id="automation">
<summary><strong>Automation</strong></summary>
<br>

Turn on **Settings › Commands from other apps** first. It is off by default,
because any app on the phone can send these. Commands are broadcasts to
`io.github.brunoalumn.pinpoint/.auto.CommandReceiver`, and each action starts
with `io.github.brunoalumn.pinpoint.action.`:

| Action | Extras | What it does |
|:--|:--|:--|
| `TELEPORT` | `to`, `linger` | Jumps to a favorite, by name, or to coordinates |
| `GO` | `to`, `by`, `linger` | Travels there by `drive`, `transit`, `walk` or `cycle`. Jumps if nothing is being mocked yet. |
| `ROUTINE` | `name` | Runs a saved routine |
| `PAUSE`, `RESUME`, `STOP` | | The same as the buttons in the app |

```sh
adb shell am broadcast -n io.github.brunoalumn.pinpoint/.auto.CommandReceiver \
  -a io.github.brunoalumn.pinpoint.action.GO --es to "43.3080,-2.0110" --es by transit --ez linger true
```

In Tasker, use **Send Intent** with the same action, package, class and extras,
and target **Broadcast Receiver**. To start from the background, set Pinpoint's
battery use to **Unrestricted**. Sent over adb, a command answers with `OK` or
the reason it was refused.

</details>

<details>
<summary><strong>Build from source</strong></summary>
<br>

Requires JDK 21 and the Android SDK (compileSdk 36, minSdk 26).

```sh
git clone https://github.com/Bruno-Alumn/Pinpoint.git
cd Pinpoint
./gradlew testDebugUnitTest assembleDebug
```

For a signed release APK, create a local `keystore.properties` (gitignored) with
`storeFile`, `storePassword`, `keyAlias` and `keyPassword`, then run
`./gradlew assembleRelease`.

</details>

<details>
<summary><strong>Architecture</strong></summary>
<br>

| Package | Contents |
|:--|:--|
| `core` | Plain Kotlin: coordinates, GPX, joystick physics, the route simulator and trip timelines |
| `mock` | The session, the foreground service that feeds Android, the joystick overlay and the tile |
| `map` | The Compose tile map: gestures, loading, caching and drawing |
| `auto` | Routines, their schedule, and commands from other apps |
| `net` | Search, routing, public transport, building outlines and elevation |
| `data`, `ui` | Storage on the phone, and the screens |

`MockSession` holds what is being mocked. The app, notification, tile and
joystick all act on it, and the service asks it for a position on every tick.

A suggested route carries a `Trip`: a speed limit for each segment and a list of
halts. `Timeline` turns that into a position for every second, with the
acceleration and braking of the vehicle and a speed for each bend. For public
transport, `TripBuilder` picks speeds and waits that meet the timetable at every
stop. Routers do not report traffic lights, so waits at junctions are estimated.

The light and dark maps are painted on the phone from OpenFreeMap vector tiles:
`VectorTile` decodes them, `MapPainter` draws the shapes and `MapLabels` places
the names. Both share one cache of about 30 MB.

</details>

---

Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors. Map tiles by [OpenFreeMap](https://openfreemap.org), © [OpenMapTiles](https://www.openmaptiles.org/). Public transport data from the [sources of Transitous](https://transitous.org/sources/).

The glass controls use [Backdrop](https://github.com/Kyant0/AndroidLiquidGlass) by Kyant, under Apache-2.0.

**GPL-3.0:** © 2026 Bruno-Alumn. See [LICENSE](LICENSE).

<sub>More apps by Bruno-Alumn: [SolStream](https://github.com/Bruno-Alumn/SolStream) · [Tuckaway](https://github.com/Bruno-Alumn/Tuckaway) · [ThockBox](https://github.com/Bruno-Alumn/ThockBox) · [Rinsewrite](https://github.com/Bruno-Alumn/Rinsewrite) · [TailClip](https://github.com/Bruno-Alumn/TailClip) · [AutoHotspot](https://github.com/Bruno-Alumn/AutoHotspot) · [Skysplit](https://github.com/Bruno-Alumn/Skysplit)</sub>
