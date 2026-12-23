package main

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"strconv"
	"strings"

	"github.com/krishnassh/darwin-maps-server/maps"
)

// basemap gets the vector tiles the map is drawn from. *maps.Maps is the real one.
type basemap interface {
	Tile(ctx context.Context, tint, kind string, z, x, y int) ([]byte, error)
	Image(ctx context.Context, tint, name string) ([]byte, error)
	Raster(ctx context.Context, kind string, z, x, y int) ([]byte, error)
}

// revision is part of tiles' addresses. Changing it with what they hold stops the map
// using ones it has kept from before.
const revision = "4"

// base is the address this server was reached at, which styles have to spell out.
func base(r *http.Request) string {
	if r.URL.Scheme == "https" || r.TLS != nil {
		return "https://" + r.Host
	}
	return "http://" + r.Host
}

// builtInStyles lists the map types, all drawn from this server's own tiles.
func builtInStyles(r *http.Request) json.RawMessage {
	satellite := base(r) + "/v1/style/satellite.json"
	list, _ := json.Marshal([]map[string]string{{
		"id":    "default",
		"name":  "Default",
		"light": base(r) + "/v1/style/light.json",
		"dark":  base(r) + "/v1/style/dark.json",
	}, {
		"id":    "satellite",
		"name":  "Satellite",
		"light": satellite,
		"dark":  satellite,
	}})
	return list
}

func addBasemap(mux *http.ServeMux, source basemap) {
	mux.HandleFunc("GET /v1/style/{file}", func(w http.ResponseWriter, r *http.Request) {
		tint := strings.TrimSuffix(r.PathValue("file"), ".json")
		var style []byte
		var err error
		if tint == "satellite" {
			style, err = satelliteStyle(base(r)+"/v1/raster/"+revision, base(r)+"/v1/tiles/"+revision+"/dark")
		} else {
			style, err = vectorStyle(base(r)+"/v1/tiles/"+revision+"/"+tint, tint)
		}
		if err != nil {
			fail(w, r, http.StatusNotFound, "There is no such map style.")
			return
		}
		reply(w, r, http.StatusOK, json.RawMessage(style))
	})

	mux.HandleFunc("GET /v1/raster/"+revision+"/{kind}/{z}/{x}/{y}", func(w http.ResponseWriter, r *http.Request) {
		z, errZ := strconv.Atoi(r.PathValue("z"))
		x, errX := strconv.Atoi(r.PathValue("x"))
		y, errY := strconv.Atoi(r.PathValue("y"))
		var data []byte
		err := maps.ErrAddress
		if errZ == nil && errX == nil && errY == nil {
			data, err = source.Raster(r.Context(), r.PathValue("kind"), z, x, y)
		}
		switch {
		case errors.Is(err, maps.ErrAddress):
			fail(w, r, http.StatusBadRequest, "There is no such map tile.")
		case err != nil:
			log.Printf("picture %s: %v", r.URL.Path, err)
			fail(w, r, http.StatusBadGateway, "The map service did not answer. Try again.")
		case data == nil:
			fail(w, r, http.StatusNotFound, "There is no picture here.")
		default:
			w.Header().Set("Content-Type", http.DetectContentType(data))
			w.Write(data)
		}
	})

	mux.HandleFunc("GET /v1/images/{tint}/{name...}", func(w http.ResponseWriter, r *http.Request) {
		data, err := source.Image(r.Context(), r.PathValue("tint"), r.PathValue("name"))
		switch {
		case errors.Is(err, maps.ErrAddress):
			fail(w, r, http.StatusBadRequest, "There is no such picture.")
		case err != nil:
			log.Printf("image %s: %v", r.URL.Path, err)
			fail(w, r, http.StatusBadGateway, "The map service did not answer. Try again.")
		case data == nil:
			fail(w, r, http.StatusNotFound, "There is no such picture.")
		default:
			w.Header().Set("Content-Type", "image/png")
			w.Write(data)
		}
	})

	mux.HandleFunc("GET /v1/tiles/"+revision+"/{tint}/{kind}/{z}/{x}/{y}", func(w http.ResponseWriter, r *http.Request) {
		z, errZ := strconv.Atoi(r.PathValue("z"))
		x, errX := strconv.Atoi(r.PathValue("x"))
		y, errY := strconv.Atoi(strings.TrimSuffix(r.PathValue("y"), ".pbf"))
		var data []byte
		err := maps.ErrAddress
		if errZ == nil && errX == nil && errY == nil {
			data, err = source.Tile(r.Context(), r.PathValue("tint"), r.PathValue("kind"), z, x, y)
		}
		switch {
		case errors.Is(err, maps.ErrAddress):
			fail(w, r, http.StatusBadRequest, "There is no such map tile.")
		case err != nil:
			log.Printf("tile %s: %v", r.URL.Path, err)
			fail(w, r, http.StatusBadGateway, "The map service did not answer. Try again.")
		default:
			w.Header().Set("Content-Type", "application/vnd.mapbox-vector-tile")
			w.Write(data)
		}
	})
}
