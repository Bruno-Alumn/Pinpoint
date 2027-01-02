# Changelog

All notable changes to Pinpoint are documented here.

## 1.15.25

Routines keep time when the phone's clock is turned back, the offline map keeps its saved areas, and the joystick, widgets and large text are easier to use.

### Reliability
- **Routines**: a stay of a set length keeps that length when the phone's clock is turned back, and the phone stays awake while the way to the next place is looked up.
- **Offline map**: a smaller cache limit, such as one from a restored backup, never goes below what the saved areas need, and updating a saved area shows its new tiles right away.
- **Altitude**: starting a route with its own elevation no longer waits for a terrain lookup that failed offline, and undoing a replaced route loads its elevation chart again.
- **Shared links**: a message with other links ahead of the map link now opens the map link.
- **Updates**: a downloaded update that turns out not to be usable is removed before another download can pick it up.

### Design
- **Joystick**: the panel can be dragged up and down all the way again instead of stopping after a few millimetres, and dragging follows the finger in right-to-left languages. Buttons and presets are larger, and the cruise lock and active preset are easier to read. Screen readers hear the exact speed.
- **Map and panels**: on wide screens messages appear at the bottom of the map, on phones they stay clear of the status pills. Numbers on the map, the live session bar and the cache list adapt to large text. Library shows tag filters as soon as a favorite has a tag.
- **Widgets**: icons stand out more, and screen readers no longer repeat text.
- **Accessibility**: download progress and search hints are no longer read out repeatedly, coordinates stay in order in right-to-left layouts, and the time picker can be scrolled sideways at large text.

## 1.15.24

Stronger location permission and background-restart reliability, tighter offline cache protection, and deeper large-text, landscape, contrast, and accessibility craft.

### Reliability
- **My location**: tapping My location with approximate-only location permission or a revoked permission no longer crashes on devices without the fused provider.
- **Routine restarts**: when Android restarts the background location service for a running routine on Android 12+, the service now enters the foreground before resuming routine steps so Android does not block the restart.
- **Skipping paused stays**: skipping out of a paused stay into a public transport step now leaves right away instead of getting stuck waiting while paused.
- **Offline maps & cache**: tile cleanup coordinates across screens and respects the cache size limit for partial saved areas, file unlinking runs atomically under the cache lock to prevent stale index entries, and failed tile refreshes are no longer counted as updated.

### Design
- **Large text & narrow screens**: numbered step circles in Directions and Routines scale with text size, route player status/ETA and distance footers stack cleanly, live session and offline pills keep their stop/cancel buttons visible, elevation/speed profile controls wrap cleanly, building fallback cards and Settings/Offline rows stack without crushing labels, and Favorite dialog tag controls adapt at 2x text.
- **Compact & landscape**: the routine preview keeps Edit and Run now pinned below the scrolling timeline, Directions avoids nested scrolling for short result lists, Library scrolls favorite tag filters with the list, and the time picker switches to keyboard entry below 540 dp height.
- **Contrast, accessibility & RTL**: unchecked backup checkboxes, mid-tone transit line badges, and satellite map credits meet stronger contrast; chips expose native switch/tab/radio states; sliders, chips, segmented controls, and icon controls meet comfortable touch targets; Settings rows avoid duplicate TalkBack focus stops; dynamic warnings and update statuses announce politely; and coordinates and altitude stay left-to-right in right-to-left locales.

## 1.15.23

Cleaner cache concurrency, stronger contrast, TalkBack focus hygiene, and RTL polish.

### Reliability
- **Offline map**: clearing one cache bucket no longer interrupts an in-flight download on another layer, clearing all cache spares tiles currently downloading, and deleting a saved area cleans up its tiles even if you leave the app right away.
- **Linger on arrival**: changing building linger settings right as a route finishes now clears the finished route cleanly instead of leaving the route player attached.
- **Restoring after a restart**: unnamed dropped pins and incomplete directions stops resume looking up their place names after Android recreates the app.

### Design
- **Accessibility**: map controls behind open screens are hidden from TalkBack and keyboard focus, redundant button announcements are removed, and tappable coordinates, tags, credits, weekday chips, and routine place prompts meet comfortable touch sizes.
- **Contrast**: tinted chips, route profile readouts, scrubbing ETAs, and warning captions use high-contrast text inks in both light and dark themes.
- **Foldables, large text & RTL**: book-mode splits account for display cutouts and right-to-left layouts, the map button capsule switches to a horizontal pill when vertical room is tight, segmented controls measure real text widths, sliders and joystick preset rows stack cleanly with large text, and routine timelines, side-rail transitions, and chart axis labels align cleanly in right-to-left layouts.

## 1.15.22

Directions, unsaved routes and map picking stay intact across restarts, foldables and large text.

### Reliability
- **Directions**: reopening directions with both places already filled in now looks up routes even after Android ended the app in the background. Public transport that had no journeys at an earlier hour is also looked up again later, and unnamed stops keep resolving once back online.
- **Unsaved routes**: an unsaved drawing is kept when Android ends the app while a routine or route is playing, including playback options changed before the track reloads from disk. Saved tracks with one snapped stop stay marked along roads.
- **Foldables**: tapping the map beside an open search while picking a place chooses that spot instead of moving a directions stop, and dragging or tapping the map no longer alters hidden routes while another screen is docked.
- **Offline map**: newly downloaded areas stay protected from cache eviction until saved, and saved storage totals update right away.
- **Linger**: changing linger settings while paused keeps speed at zero and defers building lookups until resumed.
- **Favorites**: a delayed place-name lookup no longer overwrites a favorite you moved or renamed, and updates both the dropped pin and an open edit dialog.

### Design
- **Large text**: wrapped two-line button labels tighten to their longest line so icons stay close to the words. Full-width buttons across Directions, Setup, Offline map and Routines wrap onto two lines instead of cutting off, and route controls wrap cleanly in narrow panes.
- **Contrast and spacing**: public transport line badges switch to dark ink on lighter line colors, satellite credits sit on a subtle dark pill, and collapsible dock headers keep a compact 48 dp height.
- **Foldables**: the side-rail search picker notes that you can tap the map to choose a place.

## 1.15.21

Later departures are easier to get to.

### Reliability
- **Directions**: opening directions again between the same places looks them up afresh if a journey has left since, or if they were out of reach or busy the last time.

### Design
- **Directions**: "Find later departures" appears as soon as the first journey has left. It used to wait for all of them, even those further down the list.
- **Large text**: "Find later departures" uses two lines on screens too narrow for one.

## 1.15.20

Public transport that has already left is marked, and directions say when their server is busy.

### Reliability
- **Directions**: a journey by public transport that has left since you looked it up is marked "Left". Once all of them have, "Find later departures" looks again.
- **Directions**: when the server is overloaded, the panel says that directions are busy. It used to ask you to check your connection.
- **Routes along roads**: the button to look up roads again no longer stays behind after you clear a looping imported track.

## 1.15.19

A route drawn without a connection can be put on roads later.

### Reliability
- **Routes along roads**: when the roads are out of reach, the route panel says so and has a button to look them up again. It used to say that no road route was found, and only changing the route asked again.
- **Map layers**: tapping "Update" or "Edit" on a message above the open sheet closes the sheet, so you see the screen it opens.

### Design
- **Routes along roads**: a route with more than 100 stops says that it has too many to follow roads.
- **Map layers**: a message covers the sheet's title completely instead of cutting through it.

## 1.15.18

You can see how a map download ended, and no map part gets lost on the way to storage.

### Reliability
- **Offline map**: a map part could get lost when it was stored just as the map storage was first opened, or as the last other part in its folder was removed.

### Design
- **Map layers**: messages such as "Saved" or "Connection lost" appear on the open sheet. They used to be dimmed above it, or hidden behind it with large text.
- **Offline map**: updating a saved area says so when its missing parts could not be downloaded, or when some are still missing.

## 1.15.17

Saved map areas can be updated, completed and brought back.

### Reliability
- **Offline map**: removing a saved area can be undone, and until then it stays complete on the phone.
- **Offline map**: when the connection is lost during a download, the area is saved with what has arrived. It says "Parts missing", and "Download missing parts" gets the rest.
- **Offline map**: "Update" in the menu of a saved area downloads the parts that are older than two weeks again. You no longer have to find the same view on the map.

### Design
- **Settings**: a saved area shows how far its download is, and you can cancel it there.

## 1.15.16

Typing carries on when you fold the phone, and a late "Discard" leaves a new routine alone.

### Reliability
- **Foldables**: the keyboard stays open and typing continues while you fold or unfold the phone. Screens also keep their state when the two displays differ in density.
- **Routine editor**: "Discard" on the "Your unsaved changes are back" message no longer clears another new routine that you started in the meantime.
- **Offline map**: with 24 saved areas, the most Pinpoint keeps, you can still download missing parts of an area you saved, or replace it with a larger one.

## 1.15.15

Folding or unfolding the phone leaves every screen as it was.

### Reliability
- **Foldables**: open dialogs and menus, a time being picked, the Library's filter and how far you had scrolled in Settings now survive folding and unfolding.
- **Routine editor**: discarding your unsaved changes starts again at the first step.

### Design
- **Large text**: the routine editor's title and the lines below the templates are no longer cut off on a foldable's side panel.
- **Choosing a time**: AM and PM use the app's own colors.

## 1.15.14

The routine editor keeps its place on foldables, and map areas only count as saved once you save them.

### Reliability
- **Offline map**: an area you only looked at is no longer shown as saved. One tap keeps it, without downloading it again.
- **Favorites**: renaming or moving a favorite also updates a pin that you opened there from a search or a link.
- **Routes along roads**: changing the speed to another way of travelling while the way is still being looked up no longer brings back the old way.

### Design
- **Routine editor**: folding or unfolding the phone keeps the open step and how far you had scrolled. So does "Continue editing".
- **Large text**: "Add a place" and "Route" stand below each other in the routine editor where they do not fit side by side.

## 1.15.13

Pinpoint stays where you left it: the open pin, the way it found, the map and the routine you are editing.

### Reliability
- **Favorites**: editing the favorite that is open on the map updates its pin right away. Teleport used to go to the old coordinates.
- **Routes along roads**: switching between Once and Both ways while the way is being looked up no longer leaves you with straight lines.
- **My location**: the map no longer jumps back to you if you moved it while waiting for a fix.
- **Long imported tracks**: dragging the speed slider takes less memory and work.

### Design
- **Routine editor**: after choosing a place you return to the step you added or changed, instead of the first one.

## 1.15.12

Saved routes are safe from new drawings, pausing a routine holds, and large text fits a foldable's side panel.

### Reliability
- **Saved routes**: removing every stop of an open route and drawing another one no longer saves over the first.
- **Pausing a routine** while it looks up the way now holds it until you resume. It used to set off anyway.
- **Speed and options during a routine** apply to that journey only, not to a route you had drawn before.
- **Renaming a route** that is open on the map sticks when you save it again.
- **Joystick**: a routine started from another app right after locking the joystick is no longer cancelled.

### Design
- **Large text**: Directions and Draw route stand below each other where they do not fit side by side, and the search hint is shortened instead of cut off.

## 1.15.11

Routines, routes and altitude keep going when you are offline or only take a look, and large text is cut off less.

### Reliability
- **Joystick during a routine**: opening it while the routine stays in one place no longer ends the routine. Steering still takes over.
- **Altitude**: when a route with its own elevation ends, the altitude no longer drops to sea level while the terrain is looked up, or for good without a connection.
- **Saved routes along roads** keep following the roads when Android closes Pinpoint in the background and you come back offline. They used to turn into straight lines.
- **Scheduled routines**: a start that arrives very late no longer runs a second time after the clock was set back.

### Design
- **Library**: the selected tab or tag scrolls into view when not all of them fit.
- **Large text**: coordinates, route options, schedules and tags continue on a second line instead of being cut off.

## 1.15.10

Scheduled routines hold up when the clock changes, and more text is readable where space is short.

### Reliability
- **Scheduled routines and clock changes**: setting the clock back up to half an hour no longer keeps the next start from running, or runs a routine a second time when two were due close together.
- **Joystick**: taking away the permission to appear over other apps now ends it. A locked joystick used to vanish and keep walking.

### Design
- **Map credits** no longer run into the names of places beneath them.
- **Search results and recent routes** show their details on two lines where one is too short.
- **Areas too large to download** are pointed out calmly, not as a warning.

## 1.15.9

Shared directions lead to the right place, late routines still run, and routes and widgets keep what they show.

### Reliability
- **Google Maps directions**: a shared link opens at its destination. It used to open at the start, or somewhere along the way.
- **Joystick on a route**: closing it leaves you where you steered to, instead of jumping back to the route.
- **Late routines**: opening Pinpoint while a scheduled start is running late no longer cancels it for the day.
- **Routes saved before their roads were found** follow the roads when you open them again. They used to stay in straight lines while claiming otherwise. Saving waits until the way is found.
- **Drawn routes with more than 50 stops** come back whole after Android closes Pinpoint in the background.
- **Setting the phone's clock back** no longer freezes the time other apps see with your location.
- **GeoJSON routes** are named after their file, not after a place along the way.
- **Picking a place for a routine or directions**: if Android closes Pinpoint meanwhile, you return to where you were instead of dropping a pin.

### Design
- **Widget with large text**: nothing is cut off, down to a single row. Favorites get a row each where two would show only a few letters.
- **Routines on a route** show how far along it you are, instead of the name of the route twice, in the widget and the notification.
- **Plainer words**: routes go "Both ways" instead of "Ping-pong", and tiny map downloads no longer say "0.0 MB".

## 1.15.8

Satellite and terrain maps no longer go blank far from towns, climbs are measured properly, and the widget fits its space.

### Reliability
- **Satellite and terrain in remote places**: where there are no close-up pictures, such as in deserts and mountains, the closest ones available are enlarged. The map used to stay empty.
- **Climb and descent** of recorded tracks no longer count every small wobble in the readings, which could add hundreds of meters to a flat walk.
- **Lingering in large buildings**: a kiosk or shop close to you is no longer picked over the hall you are standing in.
- **Routine templates** match your favorites by whole words, so "Network Rail" is no longer taken for "Work".
- **Map names in Hebrew, Indonesian and Yiddish** show up on phones set to those languages.

### Design
- **Widget**: it picks the layout that fits, also with larger text and while a route is running, so favorites are no longer cut off at the bottom.
- **Routes on the map** are framed with both ends clear of the map's buttons.
- **Plainer words**: update rates are in seconds, a routine step without a place shows how you get there, and lingering says "Walking back" when you return to the zone.

## 1.15.7

Saved map areas really stay, malls and museums count as buildings, and routes you drew are not lost by opening another.

### Reliability
- **Saved offline areas**: they are now kept even when they fill the whole map cache, when you clear it, and when Android frees up storage. Each one is removed only with its own bin. A cache limit smaller than your saved areas is no longer accepted, and at 24 areas Pinpoint asks you to remove one instead of dropping the oldest.
- **Lingering in large buildings**: malls, museums and palaces that OpenStreetMap stores in several pieces, such as the Dubai Mall and the Louvre, were reported as "No building".
- **Tapping the route under way** in the library shows it, instead of ending it along with its routine.
- **Drawn routes**: opening or importing another route offers to bring back the one you had not saved.
- **Backups**: adding a backup to a library in which you have since edited a routine no longer leaves two routines starting by themselves. The older one arrives with its schedule off.
- **Transit with stops**: a trip with two stops close together no longer fails. You walk between them.

### Design
- **Short names**: places such as 東京 and 서울 can be searched, and the search key looks for names of any length.
- **Coordinates in German and Dutch**: "O" is read as east on phones set to those languages.
- **Setup**: the first step is ticked off as soon as you come back from turning on Developer options.
- **Lingering**: plainer words for where you wander and how fast.
- **Floating panel**: its shadow no longer ends in square corners.
- **Saved light and dark areas** open on that map, even if you were looking at satellite or terrain.
- **Screen readers**: sliders say their value, such as "5 km/h", instead of a percentage.

## 1.15.6

Routes set off from where they should, routine edits are no longer lost, and saved map areas stay on the phone.

### Reliability
- **Routes after a stay**: when the phone had slept through a stay, the next route could begin far along its way, or already at its end. It now begins at the start.
- **Offline areas**: looking around the map no longer pushes out the areas you saved. Other parts of the map go first.
- **Holes in the map**: on phones that give apps little memory, parts of the map stayed blank or blurred, most of all on satellite and terrain. Coming back to Pinpoint after a while could leave the whole map blank until you moved it.
- **Large buildings**: lingering works in the middle of airport terminals, malls and exhibition halls, where no building used to be found.
- **Altitude below sea level**: places such as the Dead Sea, Death Valley and Baku report their real height instead of 0 m.
- **Repeat mode changed on the way**: a route played with a different repeat mode gets its way along the roads once you stop it.
- **Scheduled routines on Android 12**: a routine still starts, though possibly late, after the permission for exact alarms was taken away.
- **Battery**: the dot beside the active location pulses a few times and then rests, so the screen is not redrawn for as long as you stay.

### Design
- **Routine edits**: leaving the editor without saving says so, and offers to continue. Changes are also kept when a shared link opens in between.
- **Choosing a place with a link**: if the link cannot be opened, you are still choosing that place.
- **Names of dropped pins**: a routine saved before the address was found gets the name as well.
- **End of a routine**: shorter choices, with a line that says what each one does.
- **Theme changes**: open dialogs, and what was typed into them, stay when the phone switches between light and dark.
- **Route profile**: a drag along the chart is no longer cut off when the heights arrive.
- **Screen readers**: the joystick can be steered north, east, south and west, and stopped.

## 1.15.5

Routines carry on where they were cut off, and the map no longer stays blurred after opening.

### Privacy
- **Restoring a backup** never turns on "Commands from other apps". Whether other apps may move your location is decided on your phone, not by a file.

### Reliability
- **Saved routes in routines**: when Android restarts Pinpoint, or an update is installed, a step that follows a saved route goes on from where it had got to, at most 30 seconds earlier, instead of starting the route again.
- **Interrupted twice**: a routine is no longer lost if Pinpoint is cut off again while it looks up the way.
- **First step**: a scheduled routine starts at its first place, as the editor says. After steps had been moved or removed, it could travel there instead and run late.
- **Routines that start together**: the editor says when another routine starts at the same time, as only one of them can run. When a phone wakes up late, the routine that would be under way by then runs.
- **Undo**: bringing back a cleared route finds its way along the roads again, and stops placed since can be brought back too. Undoing a restored backup keeps the places visited since.
- **Directions**: placing two points in quick succession names both.
- **KML files**: a route is no longer named after a place along the way.

### Design
- **Sharp maps**: after opening the app, part of the map and its names could stay blurred or faint until you moved it.
- **Large screens**: all four tabs of the library fit beside the map.
- **Offline notice**: it no longer stays up on satellite and terrain maps when only the refresh of an older map part has failed.
- **Settings**: less repetition and shorter texts, and the selected option stands out more in the dark theme.
- **Updates on Android 8 to 10**: the app says that installing one ends the mock location.

## 1.15.4

From this version on, your location stays mocked when Pinpoint updates, and offline maps, long routes and links work where they used to fail.

### Privacy
- **Updates no longer end the session**: installing a new version of Pinpoint used to bring your real location back without a word. From this version on, a pin, wandering or a routine carries on by itself, usually within a few seconds. A route holds the position it had got to, at most 30 seconds earlier. Needs Android 11 or later.

### Reliability
- **Resting goes by the clock**: with "Updates while still" at 5 seconds, or with the screen off, rests while lingering lasted much longer than meant.
- **Offline maps**: downloading an area could push out parts of the same area and still say it was saved. Those parts are kept now, and whatever does not fit is reported.
- **Routes across a continent**: driving from Lisbon to Moscow, or walking from Madrid to Paris, failed with "Check your connection".
- **Older map links**: shared links that start with http:// open again.
- **Busy search**: when the search service asks for a longer pause, Pinpoint says so at once instead of searching for up to a minute.
- **Routines after a restart**: if Android restarts Pinpoint on the way to a place, the routine looks up the way from where it had got to. A step that follows a saved route still starts that route again.
- **Exports**: an export that fails, or a backup that is too large, no longer leaves an empty file behind.
- **Backups**: libraries of more than 500 routes or 2,000 favorites are restored in full, and a large backup from a newer version is recognized as such.
- **Large GeoJSON files**: files over 10 MB, which could run out of memory, are refused with a clear message.

### Design
- **Shorter settings**: permissions that are in order take one line, so what is still to be done stands out. The home screen widget moved to Display.
- **Plainer words** in Settings and the map layer sheet.

## 1.15.3

Opening another route no longer gives your real location away, and large libraries and backups stay safe.

### Privacy
- **Browsing routes stays mocked**: opening or importing a route while another one is active holds your mocked position instead of ending the session and letting the real location through.
- **No jump after a restart**: if Android restarts Pinpoint during a route, while steering, or after you close the joystick, it carries on from where you had got to (at most 30 seconds earlier) instead of jumping back to the start.

### Reliability
- **Large libraries**: playing several very long tracks could make the library too big to open again, and favorites, routes and routines would be gone. The history now keeps fewer long tracks, and larger libraries still open.
- **Large backups**: a backup with long tracks could be exported but not restored. Backups are now much smaller, can hold more, no longer run out of memory, and say so if they are still too large.
- **Routines and the joystick**: a joystick left open no longer cancels a routine. Steering away still takes over.
- **Long routines**: closing the app while editing a routine with more than 40 steps can no longer shorten it.
- **Damaged updates**: a broken release file is reported as such, not as an unsupported phone.

### Performance
- **Widget**: progress along a route is refreshed less often, above all while the screen is off.

### Design
- **Your clock**: times follow the phone's 12 or 24-hour setting everywhere.
- **Shorter lists, fewer controls**: filters appear once there is something to filter, and empty screens and routine templates are plain lists.
- **Time to react**: messages with an Undo or Update button stay for 10 seconds instead of 4, and a newer message replaces an older one at once.
- **Less repetition**: the route panel and running routines no longer say the same thing twice.

## 1.15.2

Your real location stays hidden in more situations, and updates are checked before they are installed.

### Privacy
- **Paused routes stay mocked**: changing Linger settings while a route is paused no longer lets the real location through, and a paused route keeps its position when Android restarts Pinpoint.
- **Fewer gaps**: if Android drops a location source while mocking, Pinpoint brings it back within seconds. Restarts and brief errors no longer let real positions slip in between.
- **Honest status**: the route player says so when a paused joystick has given the real location back.

### Updates
- **Checked downloads**: an update is compared with the size and SHA-256 GitHub publishes, and with the app and key it replaces, before Android's installer opens.
- **Cancel and retry**: a download can be cancelled, a failed one retried directly, and one that is already there is not fetched again.
- **No surprise stop**: while a location is being mocked, the installer waits for you, because installing ends the session.
- **Clearer messages**: a busy GitHub, a release still being published, and a phone that is too old are told apart.

### Performance
- **Faster map and search on slow connections**: requests that are no longer needed end at once instead of holding their connection until it times out.

### Design
- **Tags at a glance**: favorites show their tags as plain text instead of rows of small badges, and coordinates only when there are no tags.
- **Plainer offline maps**: the download section says how large an area is and whether it is already available, and tile counts and zoom levels are gone from downloads, messages, and cache settings.
- **Straight to the setting**: "Manage cache" and the update message open Settings at the matching section instead of the top.
- **Calmer panels**: the live session bar and offline messages lose their outlines, and the routine preview header fits on two lines.

## 1.15.1

Smoother routines after wandering, unsaved imports that survive, and calmer screens.

### Routines and Linger
- **No more jump at departure**: after wandering, a routine sets off from where you actually are instead of where you were when the trip was looked up.
- **In time for the bus**: when you wander before a bus or train, the routine walks back to the stop early and waits there. You can still skip the wait or pause it.
- **Connections are kept**: if the timetable is out of reach at departure, the connection found earlier is used instead of switching to a drive.
- **Repeating routines**: if Android restarts Pinpoint on the way back to the first place, the routine keeps travelling instead of jumping there.
- **Pausing after arrival**: resuming no longer sends the pin back to the start of a finished route.
- **Paused stays mocked**: dragging a paused route to its end no longer lets the real location through when it lingers on arrival.
- **Undisturbed rests**: changing the wander radius no longer cuts a rest short.

### Routes
- **Unsaved imports are kept**: an imported track you have not saved yet is still there after Android closes Pinpoint in the background.

### Design
- **Fewer boxes**: Settings, routine options, backup dialogs, and the elevation and speed chart use plain rows and spacing instead of nested outlines, and the routine preview no longer repeats its totals.

## 1.15.0

KML and GeoJSON routes, sharper recovery after interruptions, and a broad reliability and accessibility pass.

### New
- **KML and GeoJSON import**: open route files in either format alongside GPX, or share a route file straight to Pinpoint from another app.
- **Picks up where you left off**: if Android closes Pinpoint in the background, your open screen, pin, and unfinished routine draft come back when you return.
- **Swapped coordinates hint**: if latitude and longitude look reversed, search offers the corrected spot.
- **More coordinate formats**: search and pasted links understand more degree, minute, and second styles, and decimal commas.

### Maps and routes
- **Routes across the Pacific**: routes that cross the 180° meridian draw correctly from either side.
- **Large libraries and long routes**: 10,000-point routes and libraries with hundreds of favorites stay responsive.
- **Overlapping favorites**: tapping a stack of favorites saved at the same spot cycles through each one.
- **Offline maps**: cancelling, retrying, or running out of storage mid-download no longer leaves partial files or wrong cache sizes.

### Reliability
- **Routines**: schedules hold through time zone changes, daylight saving, midnight, and reboots.
- **Mock location**: steadier timestamps, bearing, and altitude across pause, resume, and teleport, with clean recovery if Android restarts the service.
- **Backups and saved data**: damaged entries are skipped so the rest can still be restored, and interrupted saves keep the previous copy.

### Accessibility and layout
- **Large text and landscape**: routines, directions, dialogs, the joystick, and the widget adapt to 2× text and short screens.
- **TalkBack**: clearer labels, spoken status updates, and a joystick that can be expanded without dragging.
- **Easier targets**: larger touch areas on map controls, chips, and stop rows.

## 1.14.0

Custom-radius Area Wander and live Linger controls for realistic outdoor and indoor movement anywhere.

- **Custom-radius Area Wander**: switch **Linger** between automatic OpenStreetMap **Building** footprints and an outdoor **Area** zone (`15 m` to `1 km`, with one-tap `25 m`, `50 m`, `100 m`, `250 m`, `500 m`, and `1 km` presets or Imperial equivalents) that works 100% offline with zero network lookups.
- **Interactive wander zone ring on the map**: active Area Wander renders an exact-scale translucent Signal Orange zone circle (Amber while paused) with a center anchor and radius badge across Light, Dark, Satellite, and Terrain layers, framing automatically as you resize.
- **Live Linger controls & pace tuning**: expand the Linger bar right inside the active map dock to switch between **Building** and **Area**, resize the wander radius smoothly without restarting your session (walking smoothly back inside if you shrink the ring), and tune movement rhythm across **Calm**, **Natural**, and **Active** paces.
- **Unified across the app**: configure your default Linger mode, radius, and pace in **Settings › Linger**—automatically honored by Pin Linger, Route **Linger on arrival**, Routines, notifications, the home-screen widget, and portable JSON backups.

## 1.13.0

Interactive saved favorite pins directly on the map, with smart proximity clustering, zoom-aware labels, and map tag filtering.

- **Tappable favorites on the map**: saved places now appear directly on the map as crisp warm-gold star badges across Light, Dark, Satellite, and Terrain layers—stepping aside automatically whenever an active pin, route stop, or Directions marker sits on the same spot.
- **Smart clustering & zoom-aware name pills**: nearby favorites group cleanly into compact `★ N` cluster pills at wide zooms (tapping a cluster glides straight in to expand it), while street and neighborhood views reveal collision-avoided name pills without cluttering the map.
- **One-tap actions in every mode**: tap a favorite star in **Pin** mode to select it with its name and tags ready to teleport or linger; tap it in **Route** editor to append a named stop; or tap it in **Directions** to set an origin, stop, or destination with zero geocoding delay.
- **Map layers visibility & tag filtering**: toggle **Favorites on map** (persisted and included in JSON backups) or filter visible map pins by favorite tag right inside the **Map layers** sheet, with a one-tap dismissible filter pill on the map whenever a tag filter is active.

## 1.12.2

Performance, battery efficiency, and edge-case reliability improvements across maps, offline downloads, elevation, widgets, and background mocking.

### Battery & Performance
- **Zero-cost widget sync when unused**: skipped background home-screen widget projection work and Binder IPC completely when no Pinpoint widget is pinned, while fixing Cruise Lock changes not updating pinned widgets live.
- **Faster cold start for background triggers**: restored lazy disk tile-cache loading so routine alarms, widget actions, and Quick Settings taps no longer walk the tile cache directory on startup.
- **Lower background CPU overhead**: moved foreground notification formatting off the main thread onto `Dispatchers.Default`, and eliminated redundant 25 m altitude lookup coroutines and early GPS wake pulses on GPX routes that already carry elevation.
- **Snappier map panning, offline downloads & elevation profiles**: switched live tile fetching and offline downloads to cooperative socket cancellation so panning or cancelling aborts stale HTTP connections immediately; replaced 600-coroutine offline download fan-out with a fixed 4-worker pool and lightweight MVT protobuf validation; deduplicated and parallelized Terrarium tile fetches in `Elevation.enrichPath` (eliminating 48× redundant retries offline); and eliminated per-frame `Brush`/`Path` allocations during moving live-marker frames, profile scrubbing, and layer tile animations.

### Reliability & Edge Cases
- **Smarter offline download abort**: offline map downloads now detect connection drops mid-download after consecutive network failures instead of retrying hundreds of remaining tiles.
- **Cache consistency**: clearing the Elevation or full map cache now also evicts in-memory decoded elevation tiles.
- **Paused scrubber & multi-stop transit hardening**: scrubbing a paused route now publishes `0` speed cleanly instead of flashing a movement cone; multi-stop Transit now skips malformed itinerary timestamps safely and prefers transit rides over walk-only options; and storage corruption quarantine replaces any previous `.damaged` backup cleanly.

## 1.12.1

UI/UX craft, fluid motion, visual polish, and foldable ergonomics across the app.

- **Fluid spring transitions & dock ergonomics**: added critically-damped spring sizing and crossfades across the map top bar, multi-stop Directions bar, bottom dock modes, floating status pills, and expandable sections—so the right-edge map capsule, attribution, and crosshair glide smoothly in lockstep instead of snapping.
- **Subtle live-broadcast beacon & tactile controls**: active Signal Orange status dots now breathe gently while broadcasting (and rest still when paused), paired with light haptic ticks on segmented control and map layer switches.
- **Refined empty, loading & error states**: upgraded empty states across Library and Search with matte-ceramic icon badges and inline actions, added calm pulsing skeleton rows while online search loads, added descriptive inline loading and semantic state badges in Directions, and surfaced an inline spinner when opening shared map links.
- **Unfolded & half-open foldable polish**: expanded hinge awareness to clear full vertical fold creases in book mode, center the map in the upper half with controls tucked below the crease in tabletop/flex posture, and remove duplicate bottom navigation-bar padding inside wide-screen floating side rails.
- **Light, Dark & Satellite visual craft**: fixed bottom navigation bar / gesture pill contrast over Dark and Satellite map layers in Light theme, strengthened route casing and crosshair legibility over Satellite imagery while eliminating per-frame marker allocations, and added animated checkmark selection badges in the Map layer picker.

## 1.12.0

Custom speed presets and finer speed ergonomics for the floating Joystick.

- **Custom speed presets**: configure 2 to 6 personalized joystick presets (name + exact speed from `0.5` to `200 km/h` or `0.5` to `124 mph`), reorder them, or add one-tap starter presets (*Creep*, *Stroll*, *Hatch*, *Scooter*, *City*, *Highway*) in **Settings › Joystick**, with full JSON backup and restore support.
- **One-tap preset grid on the floating Joystick**: switch directly to any saved preset in a single tap—replacing blind cycling—with active preset highlighting in Signal Orange (or Amber while paused).
- **Fine `−` / `+` speed stepper with hold-to-repeat**: nudge speed cleanly in adaptive unit-aware steps (`0.5` under 15 km/h or 10 mph, `1` in mid-range, `5` at highway speeds) with haptic ticks, or hold to sweep smoothly without wrestling a tiny slider.
- **Smoother low-speed slider & decimal precision**: an expanded nonlinear slider curve gives slow walking and indoor speeds (`0.5–15 km/h`) generous travel, while speeds below 20 display clean decimal precision (such as `9.5 km/h` or `3.5 mph`) across the joystick, Settings, and home-screen widget.

## 1.11.0

Android home-screen widget for one-tap teleporting and live session control.

- **Pinpoint Quick Control widget**: place a resizable widget right on your Android home screen to see your live mock status at a glance (Signal Orange while live, Amber while paused, Precision Teal when ready) alongside route progress bars and routine status.
- **One-tap Teleport, Pause/Resume & Stop**: teleport straight to your last place—or up to 4 saved favorites—without opening the app, and pause, resume, or stop active sessions directly from your home screen.
- **Adaptive layouts & automatic Light/Dark theme**: scales cleanly from a compact 1-row control bar (`3×1` / `4×1`) to a `4×2` favorites row or `4×3` 2×2 favorites grid with tag labels, highlighting the currently mocked favorite and adapting automatically to Light and Dark mode with zero periodic battery wakeups.
- **One-tap setup in Settings**: add the widget directly from **Settings › Setup › Home screen widget** on supported launchers, with live active-widget status.

## 1.10.0

Offline map region pre-caching, live download progress, and configurable cache management.

- **Download visible map area**: open the **Map layers** sheet (or **Settings › Storage & Offline Maps**) to pre-cache the current map view with a choice of **Overview**, **Streets**, or **Maximum** detail, live tile count and size estimates, and an inline progress card with one-tap cancellation.
- **Shared Light & Dark vector tiles**: pre-caching Light or Dark maps stores shared vector tiles that work offline across both themes at crisp sharpness, while Satellite and Terrain download their respective imagery, label, and topographic tiles.
- **Live floating download pill**: closing the Layers sheet while an offline download runs keeps it moving in the background with a compact progress pill on the map to reopen details or cancel.
- **Cache size & saved areas management**: view per-layer storage usage (Vector map, Satellite, Terrain, Elevation), choose a cache limit (**50 MB**, **100 MB**, **250 MB**, or **500 MB**), clear individual layers or the full cache, and jump to or remove saved offline areas (automatically freeing tiles unique to that area).

## 1.9.0

Routine templates, one-tap duplication, and interactive dry-run timeline previews.

- **Starter routine templates**: start faster with ready-made templates (*Workday commute*, *Workday + Gym*, *Weekend outing*, and *City walk loop*) right from **Library › Routines** or a blank Routine Editor. Templates automatically match your saved favorites and tags (such as `Home`, `Work`, `Food`, and `Errands`), highlight any remaining slots to pick, and fill repeated places like a return home in one tap.
- **Duplicate routines**: copy any routine from its Library menu or directly inside the Routine Editor with automatic unique `(Copy)` naming, preserving steps while pausing any active schedule on the copy so alarms never collide.
- **Dry-run timeline preview**: inspect an offline full-day timeline right inside the Routine Editor or from **Library › Routines › Preview timeline**—complete with arrival and departure clocks (12h/24h), estimated travel durations and distances (Metric/Imperial), stay and linger readouts, `Scheduled` vs `From now` switching, loop cycle totals, and Amber warnings whenever a step would arrive past its `Stay until` time.

## 1.8.0

Interactive elevation and speed profile charts across Route Editor and Route Player.

- **Elevation & speed profile charts**: inspect climb, descent, altitude range, average/peak speed, and stops on a clean interactive chart right inside the Route Editor and Route Player.
- **Drag or tap to inspect & scrub**: drag along the chart in the Route Editor to inspect elevation, speed, distance, and highlight the exact point on the map; drag or tap in the Route Player to scrub playback live alongside the map target ring (including Loop and Ping-pong routes).
- **Automatic GPX & terrain elevation**: imported GPX tracks with recorded elevation open their elevation chart immediately, while hand-drawn and Directions routes fetch cached terrain elevation on demand with graceful offline fallback to the speed profile.
- **Realistic speed visualization**: realistic driving, cycling, walking, and transit trips display speed curves with corner slowdowns and stop markers along the baseline, adapting automatically to Metric or Imperial units and light/dark themes.

## 1.7.0

Full Pinpoint backup and restore to portable JSON files.

- **Export backup**: back up your favorites (with tags), saved routes (with elevation, stops, and realistic trip timing), routines (with schedules), and optional settings from **Settings › Backup** to a portable `pinpoint-backup-YYYY-MM-DD.json` file.
- **Selective categories**: choose exactly which categories to include when exporting or restoring.
- **Interactive Restore preview**: importing a backup validates the file first and previews its contents, date, and live impact before changing anything.
- **Safe Merge or Replace with one-tap Undo**: **Merge** adds missing places, combines favorite tags, and avoids duplicates without deleting your existing library; **Replace** swaps only the selected categories; both leave recent history untouched and offer an immediate **Undo** action.

## 1.6.0

Multi-stop Directions across driving, walking, cycling, and public transport.

- **Add intermediate stops**: tap **+ Add stop** in Directions to add up to 4 intermediate stops (6 waypoints total) by tapping the map, searching, or picking from Favorites, Recent, or your current location.
- **Reorder, reverse & remove stops**: move any stop up or down, reverse the entire stop order in one tap, or remove a stop cleanly without losing the rest of your route.
- **Multi-stop road & transit routing**: Drive, Walk, and Cycle routes thread continuously through every stop with realistic speeds and turns, while Transit chains timetables leg by leg with natural transfer waits.
- **Numbered stop markers & adaptive layout**: origin ring, numbered Precision Teal intermediate stop badges, and destination marker appear on the map, with dynamic top-bar insets and smooth scrolling on phones and unfolded foldables.

## 1.5.0

Favorite tags and instant filtering across Library and Search.

- **Favorite tags**: organize saved places with quick-pick presets (`Home`, `Work`, `Travel`, `Food`, `Errands`) or custom tags right when saving from the map, from Recent, or via **Edit & tags** in Library.
- **Tag filter chips & badges**: filter Favorites by tag or untagged places with live counts, and see compact tag badges on favorites in Library, Search, and the Map pin panel.
- **Instant Library filter**: search across Favorites (by name, tag, or coordinates), Saved Routes, Routines, and Recent history in real time, with one-tap filter clearing.
- **Offline favorite search**: typing in Search immediately surfaces matching saved favorites—by name or tag—right above online results, even with no internet connection.

## 1.4.0

Interactive route scrubbing with live map preview and arrival clock times across route planning and playback.

- **Interactive Route Scrubber**: drag or tap the progress bar in the Route Player to jump straight to any point along a route—works for hand-drawn routes, imported GPX tracks, realistic timed trips, looping and ping-pong laps, while paused, or to rewind after arriving.
- **Live scrub preview on the map**: as you drag the scrubber, a target ring glides smoothly along the route on the map alongside live distance, percentage, activity, and ETA readouts without interrupting your mock signal until you let go.
- **Arrival clock (ETA)**: displays your estimated arrival time (respecting 12-hour and 24-hour device settings) in the Route Player, Route Editor, and Driving/Walking/Cycling Directions suggestions, plus travelled vs. total distance under the scrubber.

## 1.3.1

Major battery-efficiency, map-snappiness, and reliability improvements across the whole app.

### Battery & Performance
- **Much lower background drain**: throttled WakeLock refreshes by 99% (every 30 s instead of up to 5×/s), throttled and deduplicated notification updates (3 s screen-on, 15 s screen-off, immediate on state/mode changes), parked paused pins with zero timer wakeups, and switched foreground real-location polling to balanced power (`5 s` / `5 m`).
- **Smoother maps & controls**: isolated high-frequency mock ticks from recomposing the map, top bar, glass backdrop, and floating joystick; split tile and label fade loops; eliminated per-feature native `Path` allocations in `MapPainter`; added spatial-grid collision buckets in `MapLabels`; and coalesced rapid storage writes.
- **Snappier networking & startup**: added cooperative cancellation to HTTP requests (aborting stale search/directions/tile sockets immediately), moved leftover mock-provider cleanup off the main thread at startup, and reused a single `AltitudeConverter` instance.

### Reliability & Bug Fixes
- **Android 14–16 & permissions safety**: handled foreground-service `SecurityException` and exact-alarm revocation cleanly, eliminated the blank notification flash on Stop, fixed approximate-only (`ACCESS_COARSE_LOCATION`) crashes in `RealLocation`, and prevented overlay detach/revocation crashes while clamping the floating joystick inside system-bar insets.
- **Map & routing stability**: fixed a rapid-pan `ConcurrentModificationException` in `TileLoader`, hardened `VectorTile` protobuf decoding against malformed/OOM payloads, fixed `NaN` zoom on tight viewports in `MapState.fit()`, and guarded zero-length segments, non-finite inputs, and Doze wake spikes across `RouteSimulator`, `Timeline`, `Linger`, `Directions`, and `MockSession`.
- **Routines, GPX & updates**: fixed routine DST spring-forward drift, scheduling/cancel races, and skipping while paused; switched GPX import to bounded streaming with stricter XXE/XML handling; and added download integrity/host validation plus null-safe release parsing in `AppUpdater`.

## 1.3.0

A unified Pinpoint design, clearer live session controls, and smoother flows across every screen.

- New Precision Teal and Signal Orange visual system on warm stone (light) and deep graphite (dark) surfaces: Precision Teal marks planning, routes and pins, Signal Orange marks active mocking, Amber marks paused state, and GPS Blue is reserved exclusively for your real location.
- Updated Precision Teal app icon and matching Precision Reticle pin and crosshair on the map, with distinct origin and destination route markers and Signal Orange building outlines while lingering.
- Refined liquid glass on floating map controls with calmer refraction and stronger contrast over satellite, terrain and mixed-theme maps, paired with unified matte-ceramic cards across Search, Library, Routines, Settings and wide-screen side rails.
- First-class Live Session bar and floating live status pill for active mocking, plus a focused Route Player without redundant tabs above it.
- Split top map bar into a dedicated Search pill beside separate Library and Settings buttons, labeled **Linger** and **Directions** directly from the map center, a tighter Directions sheet with an inline **Linger on arrival** chip, and a consistent Route builder toolbar.
- One-tap **Paste** button and compact quick-pick chips in Search, breathable 4-tab Library pills with **Import GPX** and **Save to favorites** from Recent, a collapsible vertical timeline in the Routine editor, and **Battery unrestricted** status surfaced in Settings › Setup.
- Floating joystick now follows your theme (System, Dark or Light), uses Signal Orange for active steering and cruise lock, and adds larger touch targets and a clearer minimize button.
- Fixed light-theme status bar icons staying dark over Satellite and Dark map layers, and deferred the real-location permission prompt until you tap Locate or Current location.

## 1.2.1

- Use your current location in a route: as a stop, or as either end of directions.
- The back gesture goes one step back on the map, out of directions, a selected stop, the Route tab or a pin, before it leaves the app.
- Fixed the back gesture also counting as a tap on the map, which dropped pins and stops at the edge of the screen.

## 1.2.0

A calmer look, and your real location on the map.

- New light and dark maps, painted on the phone from OpenFreeMap vector tiles. Fewer labels, no shop icons, and sharp at every zoom.
- A blue dot shows your real location. While mocking, it marks the last real one known, and the mock position is orange.
- Tap the location button again while mocking to jump between the mock and the real position.
- The panel folds down to what is running after a teleport, and controls share one capsule.
- Controls over the map are liquid glass: they blur and bend the map behind them on Android 13 and newer, blur it on Android 12, and stay solid before that.
- Neutral light and dark colors, sliding segment controls and softer shapes.
- On a half-open foldable, controls stay on the left page and clear of the hinge.

## 1.1.0

Adaptive foldable and tablet layout.

- Two-pane layout on unfolded foldables (including near-square screens) and tablets: Search, Library, Routines and Settings dock as a left rail while keeping the live map visible on the right.
- Proportional side-pane sizing (45% of screen width, clamped between 330 dp and 400 dp) so the map keeps over half the screen and 4-tab controls never clip.
- Floating map controls (Layers, Joystick, My Location) anchor at bottom-right for thumb reach on wide displays, and fold/unfold transitions keep state without activity flicker.
- Offline banner, attribution and snackbars align inside the visible right-hand map viewport.

## 1.0.0

First release.

- Teleport to any place by name, address, coordinates or map link, on a standard, dark, satellite or terrain map.
- Directions by car, public transport, foot or bike, travelled at realistic speeds with corners, waits and timetabled stops.
- Lingering inside real building outlines, from a pin or at the end of a route.
- Routines that chain places through the day, by hand or on a schedule, and commands for Tasker and adb.
- Hand-drawn routes that snap to roads, with loop and ping-pong playback and GPX import and export.
- A floating joystick with adjustable speed and direction lock.
- Favorites, saved routes, history and a Quick Settings tile.
