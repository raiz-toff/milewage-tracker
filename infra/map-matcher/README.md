# Stateless Road-Snapping Gateway (`infra/map-matcher`)

Zero-storage GIS microservice for MileWage standalone clients, designed to sit behind a Cloudflare Tunnel on your home Proxmox host.

## Architecture & Privacy

- **`map-matcher` (`server.mjs`, Node 24, zero npm dependencies)**:
  - Accepts `POST /v1/map-match` with an anonymous `1e5` encoded polyline (`polyline`) and optional `tripEndpoints`.
  - Calls Valhalla `POST /trace_attributes` (`costing: "auto"`, `shape_match: "map_snap"`), converts Valhalla's `1e6` road-snapped `shape` back to `1e5` `matchedPolyline`, and extracts matched street names (`startLabel` / `endLabel`) directly from Valhalla's OSM road edges (plus optional `PHOTON_URL` reverse-geocoding if configured).
  - Enforces a `64 KB` payload cap, `1,200` vertex cap, and per-minute in-memory token-bucket rate limit (`RATE_LIMIT_PER_MIN=30`) using an ephemeral HMAC-SHA256 hash of the client IP (never logged or written to disk).
- **Graceful Offline Fallback**:
  - If the tunnel is offline, rate-limited (`429`), or left blank in `Settings → Snap routes to roads`, the Android app silently retains its local GPS polyline without blocking or alerting the driver.

## Quick Start

```bash
cd infra/map-matcher
node test.mjs
docker compose up -d --build
```

Point your Cloudflare Tunnel hostname (for example `https://gis.yourdomain.com`) to `http://127.0.0.1:8090`, then paste that HTTPS URL in the app under **`Settings → Snap routes to roads`**.
