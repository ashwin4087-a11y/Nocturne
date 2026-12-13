# External Public Services & API Policy

NOCTURNE operates with **zero paid APIs and zero API keys**. Public OpenStreetMap-ecosystem services are used on a best-effort basis with strict client-side throttling, local caching, and replaceable provider interfaces.

## 1. OpenStreetMap Nominatim (`NominatimGeocodingProvider`)
- **Endpoint:** `https://nominatim.openstreetmap.org/` (configurable via `NominatimApiClient.create(baseUrl)`).
- **Policy & Limits:** Maximum **1 request per second**, mandatory identifiable `User-Agent`, no keystroke-by-keystroke autocomplete, local Room caching (`cached_places`), no bulk scraping, no SLA.
- **Limitations:** Informal bus stops or rural boarding points may be missing or imprecisely tagged in OpenStreetMap. Manual coordinate entry is always available.

## 2. OpenFreeMap Vector Styles (`OpenFreeMapDataProvider`)
- **Styles:** `https://tiles.openfreemap.org/styles/positron` (Light) and `https://tiles.openfreemap.org/styles/dark` (Dark), configurable for self-hosted style endpoints.
- **Policy & Limits:** Free and keyless, best-effort infrastructure with no SLA. Requires visible attribution: `OpenFreeMap © OpenMapTiles · © OpenStreetMap contributors`.
- **Offline Limitations:** Base map rendering requires cached/downloaded vector tiles. When offline without tiles, NOCTURNE switches to its local radar canvas rather than fabricating map detail.

## 3. OSRM Road Routing (`OsrmRoadRoutingProvider`)
- **Endpoint:** `https://router.project-osrm.org/` (configurable for self-hosted OSRM).
- **Policy & Limits:** The public OSRM server is a **demo service**, not a guaranteed production backend. Throttled to <= 1 req/s with in-memory caching (persistent Room route caching reserved for P1.4).
- **Domain Limitation:** OSRM computes car/driving routes. Returned geometry is explicitly labeled as an **estimated road corridor**, not an official bus operator itinerary or stop list.

## 4. OpenStreetMap Railway Geometry (`OsmRailProvider` via Overpass API)
- **Endpoint:** `https://overpass-api.de/api/interpreter` (configurable).
- **Policy & Limits:** Volunteer-operated Overpass infrastructure with strict rate/concurrency limits (throttled to <= 1 request per 2 seconds, small 3.5 km station-vicinity `route=train` relation intersection, 15 s timeout, no SLA, frequent HTTP 429/504 under peak load).
- **Data Limitations:**
  - OSM `route=train` relations are incomplete, unmapped, or split across many rail networks worldwide.
  - Relations do not include live track-block allocations, temporary single-line working, or platform changes.
  - When a continuous verified rail corridor cannot be validated (e.g., missing relation, disconnected track segments, or endpoint gap > 5 km), NOCTURNE **never** substitutes OSRM road geometry or straight-line polylines; it reports `UNAVAILABLE_GEOMETRY`, disables cross-track deviation detection, and uses rail circuity (`1.15x`) for ETA estimation only.
