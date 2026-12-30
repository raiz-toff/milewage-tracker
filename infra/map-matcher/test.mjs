import assert from "node:assert/strict";
import http from "node:http";
import { createGateway, decodePolyline, encodePolyline } from "./server.mjs";

const sampleCoords = [
  { lat: 43.64785, lon: -79.38171 },
  { lat: 43.65012, lon: -79.38455 },
  { lat: 43.65322, lon: -79.38912 },
];

// 1. Polyline 1e5 & 1e6 round-trip check
const poly5 = encodePolyline(sampleCoords, 1e5);
const dec5 = decodePolyline(poly5, 1e5);
assert.equal(dec5.length, 3);
assert.ok(Math.abs(dec5[0].lat - sampleCoords[0].lat) < 1e-4);
assert.ok(Math.abs(dec5[2].lon - sampleCoords[2].lon) < 1e-4);

// 2. Mock Valhalla server returning 1e6 polyline6 + street edge names
const snappedCoords = [
  { lat: 43.6479, lon: -79.3817 },
  { lat: 43.6532, lon: -79.3891 },
];
const mockValhalla = http.createServer((req, res) => {
  res.setHeader("Content-Type", "application/json");
  res.end(
    JSON.stringify({
      shape: encodePolyline(snappedCoords, 1e6),
      edges: [{ names: ["Front Street West"] }, { names: ["Queen Street West"] }],
    }),
  );
});

await new Promise((r) => mockValhalla.listen(0, "127.0.0.1", r));
const vPort = mockValhalla.address().port;

const gw = createGateway({ valhallaUrl: `http://127.0.0.1:${vPort}`, rateLimitPerMin: 2 });
await new Promise((r) => gw.listen(0, "127.0.0.1", r));
const gPort = gw.address().port;

try {
  const health = await fetch(`http://127.0.0.1:${gPort}/healthz`);
  assert.equal(health.status, 200);

  const matchRes = await fetch(`http://127.0.0.1:${gPort}/v1/map-match`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ polyline: poly5 }),
  });
  assert.equal(matchRes.status, 200);
  const body = await matchRes.json();
  assert.equal(body.startLabel, "Front Street West");
  assert.equal(body.endLabel, "Queen Street West");
  assert.equal(decodePolyline(body.matchedPolyline, 1e5).length, 2);

  // Second request allowed (limit = 2/min), third rate-limited (429)
  const second = await fetch(`http://127.0.0.1:${gPort}/v1/map-match`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ polyline: poly5 }),
  });
  assert.equal(second.status, 200);

  const third = await fetch(`http://127.0.0.1:${gPort}/v1/map-match`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ polyline: poly5 }),
  });
  assert.equal(third.status, 429);

  process.stdout.write("map-matcher gateway tests passed\n");
} finally {
  gw.close();
  mockValhalla.close();
}
