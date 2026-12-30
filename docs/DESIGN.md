# MileWage (Standalone Public Edition) — Locked v1 Design Specification

## 1. Identity & North Star

- **Goal**: Peak performance, optimal polished UI, and strictly what is required — **100% free for everyone**.
- **Brand & Package**: Brand name **`MileWage`**, distinct Android `applicationId` **`app.milewage.standalone`** so it installs side-by-side next to self-hosted `MileWage` (`app.milewage.phone`).
- **Design System**: MileWage Material 3 **Asphalt (`#101214`) & Lane Yellow (`#FFC21F`)** (plus accent swatches & Android 12+ wallpaper option), zero decorative row-icon clutter, zero helper-paragraph essays, and at most one Lane Yellow primary action per screen.
- **v1 Surface**: **Standalone Native Android Only** (Kotlin + Jetpack Compose + Room SQLite WAL). Zero user accounts, zero cloud database, zero earnings/expenses/gamification bloat.
- **v2 Web Path**: Portable `.milewage` backup files allow a future static Web Viewer to open, filter, map, and print mileage logs purely client-side with zero backend database.

---

## 2. Complete UX & Screen Architecture

### Onboarding (2 Crisp Screens, Runs Once)
1. **Quick Setup**:
   - **Distance unit**: `Kilometres` / `Miles` (auto-selected from device locale).
   - **Vehicle name**: Single text field (defaults to `"My car"` if left blank).
   - **Mileage rate *(optional)***: Simple rate per km/mi (e.g. `0.72`, with currency symbol). **No built-in country tax tables and no country picker** — works universally in every country with zero annual tax-table maintenance. If left blank, all dollar/deduction cells hide cleanly across the app.
   - Secondary link: **`Import backup (.milewage)`** (restores settings, vehicles, and shifts in 1 tap).
   - Primary button: **`Continue`**.
2. **Guided Permissions**:
   - Step-by-step Android permission ladder (`Precise location` → `Allow all the time` → `Notifications` → `Unrestricted battery`, with Samsung/OEM deep-link instructions) + `Set up later` so drivers never struggle with Android killing background GPS.

### Main App — Strictly 3 Bottom Tabs (`Home` · `Shifts` · `Settings`)

#### Tab 1: `Home`
- **Idle State (fits 1 viewport)**:
  - `Today / Week / Month` segmented summary card: `Distance driven` (hero tabular figure) + `Shifts` (`business distance`) + `Est. deduction` *(shown only when user configured a mileage rate)*.
  - Conditional caught-drive banner (`Drive in progress` or `N drives to review`) *only* when unclaimed background movements exist.
  - Inline vehicle chips *only* when 2+ active vehicles exist.
  - 64 dp Lane Yellow **`Start shift · <Vehicle>`** — **1-tap instant** (never blocked by an odometer modal!).
- **Running Shift Cockpit**:
  - `● Recording` pill (or warning card *only* if paused/problem).
  - Unified instrument card: `Time`, `Distance`, and `Est. deduction` *(if rate set)*.
  - 64 dp **`End shift`** (with `< 2 min / < 160 m` accidental-start discard option).

#### Tab 2: `Shifts`
- **Top Bar**: `Shifts`, **`Export`** (opens clean Mileage Report sheet to pick year/date-range + vehicle and export **PDF** or **CSV**), and **`+`** (add a manual missed shift).
- **Inline `"To review"` Inbox *(top of list, only when auto-recorded drives exist)***:
  - Eliminates a separate `Movement log` screen!
  - Each auto-recorded background drive shows distance, time/street range, and 1-tap **`Save as shift`**, **`Combine`** (when 2+ drives selected), or **`Dismiss`** (plus `"Include your drive so far?"` when tapping `Start shift` mid-drive).
- **Weekly Shifts List**: Sticky week headers + clean shift rows (`Day · Time`, `Distance`).
- **Shift Detail**:
  - **Unified Summary & Map Card**: `Total distance`, embedded interactive **MapLibre Native** street map (`OpenFreeMap` vector tiles styled in Asphalt & Lane Yellow; automatic offline fallback to `RouteSketch` Canvas), `Business distance`, `Time`, and `Est. deduction` *(if rate set)*.
  - **Trips *(shown only when stops/sub-trips exist or added)***: Chronological legs (`Start street → End street` when enriched, else time range) with a 1-tap **`Business` / `Personal`** toggle + optional purpose + `+ Add trip`. (All `Active / Deadhead / high confidence` jargon removed.)
  - **Odometer**: Single-line `Start reading` and `End reading` (on-demand entry).
  - **Notes** + top-right menu (**`Edit times & vehicle`** [recomputes from raw fixes if available], **`Delete shift`**).

#### Tab 3: `Settings` (4 Lean Groups)
1. **Vehicles & Rate**: `Vehicles` (add / rename / archive), `Mileage rate` (optional per-unit rate + currency, or off for distance-only), `Units` (`km / mi`, `12h / 24h`, week start).
2. **Tracking**: `Permissions`, `Auto-record drives` (zero-GPS parked sleep, `<15%` battery pause), `Snap routes to roads` (on by default via stateless tunnel; anonymous trace only; silent offline fallback), `“Still on shift?” reminder`, `Odometer reminder` *(off by default)*.
3. **Export & Backup**: `Export mileage report (PDF / CSV)`, `Export backup (.milewage)` *(plain compressed JSON by default + optional `"Protect with password"` AES-256-GCM checkbox)*, `Import backup (.milewage)`.
4. **Appearance & About**: `Theme`, `Colour` (Lane yellow, accents, wallpaper), `Version` (licences & diagnostics).

---

## 3. Data & Protocol Contracts

### Local Room SQLite Schema
- `vehicles`: `id` (UUID), `name`, `kind`, `archived_at`, `created_at`
- `shifts`: `id` (UUID), `vehicle_id`, `status` (`running` | `ended`), `started_at`, `ended_at`, `local_date`, `total_m`, `business_m`, `personal_m`, `raw_polyline`, `matched_polyline`, `start_label`, `end_label`, `enrichment_state`, `notes`, `updated_at`
- `trips`: `id` (UUID), `shift_id`, `kind` (`business` | `personal`), `source` (`auto` | `manual`), `started_at`, `ended_at`, `distance_m`, `start_label`, `end_label`, `purpose`
- `odometer_readings`: `shift_id`, `kind` (`start` | `end`), `reading_m`, `recorded_at`
- `fixes` (30-day local GNSS ring buffer for running shifts & time-edit recalculation)
- `movements` + `movement_fixes` (14-day local auto-recorded pre-buffer)

### Portable `.milewage` Backup Bundle (`schemaVersion: 1`)
- Default: Gzipped UTF-8 JSON (`magic: "MILEWAGE"`, `encrypted: false`, `profile`, `vehicles`, `shifts` with nested `trips`, `odometer`, and encoded `polyline`).
- Optional Password Mode: Envelope JSON (`magic: "MILEWAGE_ENC"`, `kdf: "PBKDF2-HMAC-SHA256"`, `iterations: 210000`, `salt`, `iv`, `cipher: "AES-256-GCM"`, `payload` -> gzipped JSON).

### Optional Stateless Home-Server GIS Endpoint (`/v1/map-match`)
- Containerized **Valhalla + Photon** service behind a rate-limited Cloudflare Tunnel on your Proxmox host.
- Accepts anonymous `{ points: [[latE7, lonE7, tSec], ...] }` (`<= 48 KB`, no user/device ID), returns `{ matchedPolyline, startLabel, endLabel, tripLabels }`, and logs/stores zero coordinates.
