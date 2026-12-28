# Watch n Maps

A phone+watch navigation system where the phone does all the work and the watch is a live viewer.

## Architecture

- **Phone app** (minSdk 26): Handles location, routing, re-routing, and time estimates. Dark mode UI.
- **Watch app** (minSdk 25): Live map viewer that follows the user, shows the route line, next turn, distance and time left. Uses Wear OS data layer to communicate with the phone.

## How They Work Together

- **Phone**: Fetches map tiles from OpenStreetMap via osmdroid, computes routes using OSRM, handles GPS location, and sends data to the watch.
- **Watch**: Requests and caches map tiles, draws the route line and user marker, shows navigation info. Keeps last known map/route when connection drops.
- **Communication**: Wear OS data layer (Google Play services) via messages for commands and small data, suitable for tile coordinates and navigation state.

## Free Services Used (No Paid API Keys)

- **Map tiles**: OpenStreetMap raster tiles via osmdroid (no API key required)
- **Geocoding**: OpenStreetMap Nominatim (User-Agent required, rate limited, cached)
- **Routing**: OSRM public demo server (free, rate limited, cached)

## Target Devices

- **Watch**: Oppo Watch 46mm, Wear OS 2.21 on Android 9 (API 28), Snapdragon Wear 3100
- **Phone**: Normal Android app, minSdk 26

## Kotlin - Single Gradle Project

One project with two modules:
- `:phone` - the phone application
- `:watch` - the watch application

## Installation

### Prerequisites

1. Android phone with ADB debugging enabled
2. Wear OS watch on same Wi-Fi network
3. Wear Installer 2 app on the phone

### Step 1: Install Phone APK

1. Connect your phone to your computer via USB
2. Enable ADB debugging on your phone: **Settings → About phone → Tap "Build number" 7 times → Developer options → USB debugging**
3. Enable **Debug over Wi-Fi** on your phone (in Developer options)
4. Install the phone APK:
   ```bash
   adb install phone/build/outputs/apk/debug/phone-debug.apk
   ```

### Step 2: Install Watch APK via Phone

1. Install **Wear Installer 2** from the Play Store on your phone
2. Open Wear Installer 2 and click "Install APK"
3. Select the watch APK: `watch/build/outputs/apk/debug/watch-debug.apk`
4. The watch installer will install the app on your watch via Bluetooth

### Step 3: Connect Phone and Watch

1. Ensure both phone and watch are on the same Wi-Fi network
2. Make sure the phone and watch are paired via Bluetooth
3. Open the **Watch n Maps** app on your phone
4. Tap **"Connect to Watch"** - the app will detect the connected watch via the data layer
5. The watch will show "Connected" status

## Usage

### On the Phone App

1. **Current Location**: Your GPS location is automatically detected and shown on the map
2. **Search Destination**: Tap the search button to find a place (using OpenStreetMap Nominatim)
3. **Choose Destination**: Select a destination from search results
4. **Route**: The phone computes the route using OSRM and displays it on the map
5. **Start Navigation**: Tap start - the route line appears and navigation begins
6. **Stop Navigation**: Tap stop to end navigation
7. **Re-route**: If you go off the route, the phone will automatically re-route

### On the Watch App

1. **Live Map**: Shows the live map following your location
2. **User Marker**: Blue marker showing your current position
3. **Route Line**: The planned route in purple
4. **Distance**: Distance remaining on the route
5. **Time Left**: Estimated time to destination
6. **Next Turn**: Upcoming turn instruction
7. **Re-center**: Button to recenter the map on your position
8. **Zoom In/Out**: Buttons for adjusting map zoom
9. **"Phone not connected"**: Red indicator appears when the link drops

## Battery & Performance

- Location updates every 5 seconds while moving, 2 seconds fastest
- Location stops when app is in background or watch screen is off
- Both apps are light on battery - only active when navigating
- Map tiles are cached on watch storage, never re-requested

## Project Structure

```
Watch_n_mobile_Maps/
├── settings.gradle.kts         # Root Gradle settings
├── phone/                     # Phone module
│   ├── build.gradle.kts       # Phone dependencies
│   ├── src/main/java/...     # Phone Kotlin source
│   └── src/main/res/...      # Phone resouces
├── watch/                     # Watch module
│   ├── build.gradle.kts       # Watch dependencies
│   ├── src/main/java/...     # Watch Kotlin source
│   └── src/main/res/...      # Watch resources
├── .github/workflows/
│   └── build-apks.yml         # GitHub Actions for building APKs
└── README.md                  # This file
```

## Services Used

| Service | Purpose | Cost |
|---------|---------|------|
| OpenStreetMap + osmdroid | Map tiles (raster) | Free |
| OSRM | Route calculation | Free |
| OpenStreetMap Nominatim | Geocoding | Free (rate limited) |

## Attribution

- Map tiles: OpenStreetMap contributors, CC-BY-SA
- Follow OpenStreetMap tile usage rules and Nominum rate limits

## Testing

- Unit tests for tile math, message format, route parsing, and re-route logic
- Gradle build verified for both apps
- Cloud builds tested via GitHub Actions

## Generated APKs

Release APKs are available in the GitHub Releases page.

---

Built with ❤️ using Kotlin, OSMDroid, and OpenStreetMap services.