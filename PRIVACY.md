# Privacy Policy for Milewage Tracker

Last updated: December 29, 2026

Milewage Tracker (`app.milewage.standalone`) is a free and open-source Android application that records driving mileage on your phone. It does not require a user account, a cloud subscription, or a proprietary server.

## 1. Data Stored on Your Phone

All application data stays in a local SQLite database inside the private storage directory of your phone:

1. Shifts, start and end timestamps, and route polylines (compressed GPS path lines).
2. Sub-trip distances and Business or Personal classifications.
3. Vehicle names, vehicle types, notes, and optional odometer readings.
4. Optional mileage rate and display preferences.
5. Temporary raw GPS fixes for recent drives, which the app prunes automatically after 30 days (14 days for unclaimed background drives).

Milewage Tracker includes zero analytics SDKs, zero advertising SDKs, zero crash-reporting trackers, and zero Google Play Services libraries.

## 2. Background Location Disclosure

Milewage Tracker requests foreground location (`ACCESS_FINE_LOCATION`) and optional background location (`ACCESS_BACKGROUND_LOCATION`) for two features on your phone:

1. Active shift recording: continues logging your road distance while your screen is off or while you use navigation and delivery apps.
2. Auto-record drives: uses the low-power motion sensor of the phone to detect forgotten drives while no shift is active and saves them locally for you to review or dismiss. Auto-record pauses automatically when unplugged battery drops to 15 percent or below.

Location coordinates never leave your phone unless you export a report or backup file yourself, or unless you configure an optional road-snapping server.

## 3. Map Tiles and Optional Road Snapping

1. Street maps on the Shift Detail screen load vector map tiles over HTTPS from OpenFreeMap (`tiles.openfreemap.org`) using MapLibre Native. Tile requests fetch map regions for display and do not transmit your saved shifts, vehicle names, or identity. When your phone is offline, the app falls back to an offline route canvas automatically.
2. Road snapping (`Settings -> Snap routes to roads`) is optional and disabled until you enter an HTTPS endpoint URL. When you configure an endpoint, the app sends only the anonymous polyline coordinates of an ended shift (`POST /v1/map-match`) to snap the path to road geometry and read street names. It sends zero user IDs, device IDs, or vehicle names.

## 4. Exports and Backups

When you export a PDF report, a CSV spreadsheet, or a `.milewage` backup file, Android writes the file only to the destination or share target that you select. You can encrypt `.milewage` backup files on your phone with a password using PBKDF2-HMAC-SHA256 (210,000 iterations) and AES-256-GCM.

## 5. Deleting Your Data

You can delete any individual shift inside the app. Uninstalling Milewage Tracker or clearing its storage in Android system settings permanently deletes the local SQLite database and all recorded data on the device.

## 6. Contact and Source Code

The complete source code is public under the GNU Affero General Public License v3.0 at https://github.com/raiz-toff/milewage-tracker. You can report privacy or security questions through GitHub Issues on that repository.
