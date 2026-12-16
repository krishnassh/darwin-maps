# Darwin Maps server

Implements [the backend API](API.md) with Apple Maps data, in Go. It needs no Apple developer account or key: it calls the endpoints that
the maps.apple.com web page uses.

The Android app builds this in and runs it on the phone, so it needs no hosting. It can also
be run by itself:

```sh
go run .        # PORT=8080 by default
go test ./...   # no network needed
```

## What comes from where

| | |
|---|---|
| Search, routes, turn instructions | maps.apple.com |
| Map style and tiles | Apple's tiles, through [darwin-maps-server](https://github.com/krishnassh/darwin-maps-server), replaceable with `STYLES_FILE` |
| Fonts for map labels | [OpenFreeMap](https://openfreemap.org) |

## Limits

- **It can break without warning.** The endpoints are private to Apple, and the tests run
  against a stand-in, so they cannot tell when Apple changes something.
- **Terms:** Apple does not permit this use, or its data on a non-Apple map. The server
  presents itself as a browser, and Apple may block it.
- The server is unauthenticated and does not limit requests. If you host it, rate-limit it.
