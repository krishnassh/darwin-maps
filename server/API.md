# Backend API

What the Android app expects from the maps server. It is three JSON endpoints plus map
styles and tiles. The app draws the map, measures distances along a route, follows the GPS
position, detects leaving the route and speaks the prompts, so the server does none of that.

## Basics

- The app includes this server and runs it on the phone. With `EMBEDDED` set it opens no
  port: each line on its input is `id target`, e.g. `7 /v1/styles`, answered on its output by
  `id status body`; the body of a tile or
  picture is base64. `cancel id` gives up on a request, which then gets no answer. It exits when its input closes. Run without it, it serves the same over HTTP.
- Requests are unauthenticated `GET`s. Responses are UTF-8 JSON; gzip them.
- Coordinates in query strings are `latitude,longitude`. Coordinates in route geometry are
  `[longitude, latitude]`, as in GeoJSON.
- On failure, answer with a non-2xx status and `{"error": "A sentence to show the user"}`.
- The app gives up after 15 seconds without data.

## `GET /v1/styles`

The map types on offer. The first one is the default. With only one, the app hides the
map type button.

```json
{
  "styles": [
    {
      "id": "default",
      "name": "Default",
      "light": "https://maps.example.com/styles/light.json",
      "dark": "https://maps.example.com/styles/dark.json"
    },
    {
      "id": "satellite",
      "name": "Satellite",
      "light": "https://maps.example.com/styles/satellite.json"
    }
  ]
}
```

- `light` and `dark` are absolute URLs of [MapLibre style documents](https://maplibre.org/maplibre-style-spec/).
  The tiles, sprites and fonts they point to are yours to serve. `dark` is optional.
- Put the data's attribution in each source's `attribution` field; the app shows it.
  OpenStreetMap data requires this.

## `GET /v1/search`

| Parameter  | Meaning |
|------------|---------|
| `q`        | Free text. Sent for typed searches, and for suggestions while the text is typed, so answer part of a word too. |
| `category` | Sent instead of `q` by the category buttons: `restaurants`, `coffee`, `gas`, `hotels`, `groceries` or `parking`. |
| `near`     | `lat,lon` of the middle of the screen. Rank nearby results higher. Always sent with `category`; may be absent with `q`. |
| `limit`    | Most results to return. |

```json
{
  "places": [
    {
      "id": "node/6933256729",
      "name": "Ferry Building",
      "address": "Harry Bridges Plaza, San Francisco",
      "lat": 37.7947815,
      "lon": -122.393678
    }
  ]
}
```

Order the results best first: when the user types a start or destination for directions,
the app takes the first one. `name`, `lat` and `lon` are required. `address` is one display
line. No results is `{"places": []}` with status 200.

## `GET /v1/place`

What the card about one place shows, read from Apple's public page for it. `id` is a place's
`id` from a search; only numeric ones have a page. `lang` is as for search.

```
GET /v1/place?id=11185518534925965097
```

```json
{
  "name": "Tampa",
  "category": "City · Florida, US",
  "location": ["Hillsborough County", "Florida", "United States"],
  "lat": 27.9479, "lon": -82.4573,
  "facts": [{"title": "Population", "value": 399700, "unit": "count"}],
  "about": {"text": "Tampa is a city…", "url": "https://en.wikipedia.org/wiki/Tampa,_Florida"},
  "photos": [{"title": "Sights", "url": "https://…", "credit": "Getty Images"}],
  "guides": [{"title": "Tampa Essentials", "publisher": "Local Lists", "image": "https://…", "url": "https://…"}]
}
```

`unit` is `count`, `meters` or `square_kilometers`. A business may also have `phone`,
`website` and `rating` (`percent` and `count`). `about`, `rating` and the rest are left out
when Apple has nothing; `404` means it has no page at all.

## `GET /v1/route`

| Parameter | Meaning |
|-----------|---------|
| `from`    | `lat,lon` |
| `to`      | `lat,lon` |
| `mode`    | `driving`, `walking` or `cycling` |
| `lang`    | Language for instructions, e.g. `en-US` |
| `avoid`   | Optional: `tolls`, `highways` or `tolls,highways`. Driving only. |

```json
{
  "routes": [
    {
      "name": "The Embarcadero",
      "distance": 2066,
      "duration": 209,
      "note": "Fastest route",
      "geometry": [[-122.3937, 37.7955], [-122.3951, 37.7968], [-122.4098, 37.8087]],
      "steps": [
        { "at": 0, "type": "STRAIGHT", "instruction": "Drive northwest on The Embarcadero." },
        { "at": 1, "type": "SLIGHT_RIGHT", "instruction": "Bear right." },
        { "at": 2, "type": "ARRIVE", "instruction": "Your destination is on the right." }
      ]
    }
  ]
}
```

- Best route first; alternatives after it. No route is `{"routes": []}` with status 200.
- `distance` is in metres and `duration` in seconds.
- `name` and `note` are optional.
- `geometry` needs at least two points, detailed enough to follow the roads. The app treats
  readings that keep moving away, more than about 50 m from this line (30 m cycling, 20 m
  walking), as leaving the route and asks for a new one.
- `steps` are in order. `at` is the index into `geometry` where the manoeuvre happens.
- `instruction` is shown and spoken as written. Steps without one are ignored.
- `type` picks the arrow: `STRAIGHT`, `ARRIVE`, `LEFT_TURN`, `RIGHT_TURN`, `SLIGHT_LEFT`,
  `SLIGHT_RIGHT`, `SHARP_LEFT`, `SHARP_RIGHT`, `KEEP_LEFT`, `KEEP_RIGHT`, `RAMP_LEFT`,
  `RAMP_RIGHT` or `U_TURN`. Anything else draws straight ahead.
