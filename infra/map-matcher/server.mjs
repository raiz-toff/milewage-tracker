import crypto from "node:crypto";
import http from "node:http";

/**
 * Stateless, zero-storage road-snapping & street-label gateway for MileWage standalone apps.
 *
 * Privacy guarantees:
 * - Zero database, zero disk writes, zero coordinate or IP logging.
 * - Rate-limiting hashes client IPs in memory with a per-boot random secret and purges idle buckets.
 */

export function decodePolyline(encoded, precision = 1e5) {
  if (typeof encoded !== "string" || encoded.length === 0) return [];
  const points = [];
  let index = 0;
  let lat = 0;
  let lon = 0;
  while (index < encoded.length) {
    let result = 0;
    let shift = 0;
    let b;
    do {
      if (index >= encoded.length) return points;
      b = encoded.charCodeAt(index++) - 63;
      if (b < 0) return points;
      result |= (b & 0x1f) << shift;
      shift += 5;
    } while (b >= 0x20);
    lat += (result & 1) !== 0 ? ~(result >> 1) : result >> 1;

    result = 0;
    shift = 0;
    do {
      if (index >= encoded.length) return points;
      b = encoded.charCodeAt(index++) - 63;
      if (b < 0) return points;
      result |= (b & 0x1f) << shift;
      shift += 5;
    } while (b >= 0x20);
    lon += (result & 1) !== 0 ? ~(result >> 1) : result >> 1;

    points.push({ lat: lat / precision, lon: lon / precision });
  }
  return points;
}

export function encodePolyline(points, precision = 1e5) {
  if (!Array.isArray(points) || points.length === 0) return "";
  let out = "";
  let prevLat = 0;
  let prevLon = 0;
  for (const p of points) {
    const lat = Math.round(p.lat * precision);
    const lon = Math.round(p.lon * precision);
    out += encodeSigned(lat - prevLat);
    out += encodeSigned(lon - prevLon);
    prevLat = lat;
    prevLon = lon;
  }
  return out;
}

function encodeSigned(num) {
  let v = num < 0 ? ~(num << 1) : num << 1;
  let chunk = "";
  while (v >= 0x20) {
    chunk += String.fromCharCode((0x20 | (v & 0x1f)) + 63);
    v >>>= 5;
  }
  chunk += String.fromCharCode(v + 63);
  return chunk;
}

export function createGateway({
  valhallaUrl = process.env.VALHALLA_URL || "http://valhalla:8002",
  photonUrl = process.env.PHOTON_URL || "",
  rateLimitPerMin = Number(process.env.RATE_LIMIT_PER_MIN || 30),
  maxBodyBytes = 64 * 1024,
  maxVertices = 1200,
} = {}) {
  const bootSecret = crypto.randomBytes(32);
  const buckets = new Map();

  function allowRequest(req) {
    const rawIp =
      req.headers["cf-connecting-ip"] ||
      String(req.headers["x-forwarded-for"] || "").split(",")[0].trim() ||
      req.socket?.remoteAddress ||
      "anon";
    const key = crypto.createHmac("sha256", bootSecret).update(String(rawIp)).digest("hex").slice(0, 24);
    const now = Date.now();
    let b = buckets.get(key);
    if (!b || now - b.windowStart >= 60_000) {
      b = { windowStart: now, count: 0 };
      buckets.set(key, b);
    }
    b.count += 1;
    if (buckets.size > 10_000) {
      for (const [k, v] of buckets) {
        if (now - v.windowStart >= 60_000) buckets.delete(k);
      }
    }
    return b.count <= rateLimitPerMin;
  }

  async function reverseLabel(lat, lon) {
    if (!photonUrl) return null;
    try {
      const u = `${photonUrl.replace(/\/$/, "")}/reverse?lat=${encodeURIComponent(lat)}&lon=${encodeURIComponent(lon)}&limit=1`;
      const res = await fetch(u, { signal: AbortSignal.timeout(3000) });
      if (!res.ok) return null;
      const data = await res.json();
      const props = data?.features?.[0]?.properties;
      if (!props) return null;
      return [props.street || props.name, props.district || props.city].filter(Boolean).join(", ") || null;
    } catch {
      return null;
    }
  }

  function firstEdgeName(edges) {
    if (!Array.isArray(edges)) return null;
    for (const e of edges) {
      if (Array.isArray(e?.names) && e.names.length > 0 && e.names[0]) return String(e.names[0]);
    }
    return null;
  }

  function lastEdgeName(edges) {
    if (!Array.isArray(edges)) return null;
    for (let i = edges.length - 1; i >= 0; i--) {
      const e = edges[i];
      if (Array.isArray(e?.names) && e.names.length > 0 && e.names[0]) return String(e.names[0]);
    }
    return null;
  }

  const server = http.createServer(async (req, res) => {
    res.setHeader("Content-Type", "application/json; charset=utf-8");
    res.setHeader("Cache-Control", "no-store");

    if (req.method === "GET" && req.url === "/healthz") {
      res.writeHead(200);
      res.end(JSON.stringify({ ok: true }));
      return;
    }

    if (req.method !== "POST" || req.url !== "/v1/map-match") {
      res.writeHead(404);
      res.end(JSON.stringify({ error: "not_found" }));
      return;
    }

    if (!allowRequest(req)) {
      res.writeHead(429, { "Retry-After": "60" });
      res.end(JSON.stringify({ error: "rate_limited" }));
      return;
    }

    const chunks = [];
    let total = 0;
    for await (const chunk of req) {
      total += chunk.length;
      if (total > maxBodyBytes) {
        res.writeHead(413);
        res.end(JSON.stringify({ error: "payload_too_large" }));
        return;
      }
      chunks.push(chunk);
    }

    let payload;
    try {
      payload = JSON.parse(Buffer.concat(chunks).toString("utf8"));
    } catch {
      res.writeHead(400);
      res.end(JSON.stringify({ error: "invalid_json" }));
      return;
    }

    const rawPoly = payload?.polyline || payload?.encodedPolyline;
    if (typeof rawPoly !== "string" || rawPoly.length === 0) {
      res.writeHead(400);
      res.end(JSON.stringify({ error: "missing_polyline" }));
      return;
    }

    const coords = decodePolyline(rawPoly, 1e5);
    if (coords.length < 2 || coords.length > maxVertices) {
      res.writeHead(400);
      res.end(JSON.stringify({ error: "invalid_vertex_count" }));
      return;
    }

    let matchedPolyline = null;
    let valhallaStart = null;
    let valhallaEnd = null;

    try {
      const valhallaBody = {
        shape: coords.map((c) => ({ lat: c.lat, lon: c.lon })),
        costing: "auto",
        shape_match: "map_snap",
        filters: {
          attributes: ["shape", "edge.names"],
          action: "include",
        },
      };
      const vRes = await fetch(`${valhallaUrl.replace(/\/$/, "")}/trace_attributes`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(valhallaBody),
        signal: AbortSignal.timeout(8000),
      });
      if (vRes.ok) {
        const vJson = await vRes.json();
        if (typeof vJson?.shape === "string" && vJson.shape.length > 0) {
          // Valhalla returns polyline6 (1e6); re-encode to 1e5 for Android & standard web viewers.
          const snapped6 = decodePolyline(vJson.shape, 1e6);
          if (snapped6.length >= 2) {
            matchedPolyline = encodePolyline(snapped6, 1e5);
          }
        }
        valhallaStart = firstEdgeName(vJson?.edges);
        valhallaEnd = lastEdgeName(vJson?.edges);
      }
    } catch {
      // Fall through gracefully: client keeps its raw polyline if Valhalla is unreachable.
    }

    const first = coords[0];
    const last = coords[coords.length - 1];
    const startLabel = (await reverseLabel(first.lat, first.lon)) || valhallaStart;
    const endLabel = (await reverseLabel(last.lat, last.lon)) || valhallaEnd;

    const rawTrips = Array.isArray(payload?.tripEndpoints) ? payload.tripEndpoints.slice(0, 25) : [];
    const tripLabels = [];
    if (photonUrl && rawTrips.length > 0) {
      for (const t of rawTrips) {
        if (!t?.tripId || typeof t.startLatE7 !== "number" || typeof t.endLatE7 !== "number") continue;
        const sLbl = await reverseLabel(t.startLatE7 / 1e7, t.startLonE7 / 1e7);
        const eLbl = await reverseLabel(t.endLatE7 / 1e7, t.endLonE7 / 1e7);
        tripLabels.push({ tripId: String(t.tripId), startLabel: sLbl, endLabel: eLbl });
      }
    }

    res.writeHead(200);
    res.end(
      JSON.stringify({
        matchedPolyline,
        startLabel: startLabel || null,
        endLabel: endLabel || null,
        tripLabels,
      }),
    );
  });

  return server;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const port = Number(process.env.PORT || 8090);
  const srv = createGateway();
  srv.listen(port, "0.0.0.0", () => {
    process.stdout.write(`milewage-map-matcher listening on :${port}\n`);
  });
}
