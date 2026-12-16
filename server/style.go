package main

import (
	"encoding/json"
	"maps"
	"slices"

	darwin "github.com/krishnassh/darwin-maps-server/maps"
)

type object = map[string]any

// vectorStyle is maps.Style with buildings, and land that stays while zooming. tiles is where tiles are asked for.
func vectorStyle(tiles, tint string) ([]byte, error) {
	data, err := darwin.Style(tiles, tint)
	if err != nil {
		return nil, err
	}
	var style struct {
		Version int               `json:"version"`
		Glyphs  string            `json:"glyphs"`
		Sources map[string]object `json:"sources"`
		Layers  []object          `json:"layers"`
	}
	if err := json.Unmarshal(data, &style); err != nil {
		return nil, err
	}
	// Apple has places up to this zoom, many more of them than at 15, where maps.Style stops.
	if places, ok := style.Sources["poi"]; ok {
		places["maxzoom"] = placeZoom
	}
	keepLand(tiles, style.Sources, &style.Layers)
	namesOfRoadsFirst(&style.Layers)
	addBuildings(tiles, tint, style.Sources, &style.Layers)
	return json.Marshal(style)
}

// The closest zoom Apple has places for.
const placeZoom = 17

// namesOfRoadsFirst moves the road tiles' names to the top, where they are placed before
// all others, so that the many places do not crowd them out.
func namesOfRoadsFirst(layers *[]object) {
	at := slices.IndexFunc(*layers, func(l object) bool { return l["id"] == "road-roadnames" })
	if at >= 0 {
		names := (*layers)[at]
		*layers = append(slices.Delete(*layers, at, at+1), names)
	}
}

// Apple also has a base tile at this zoom, with finer parks and squares.
const closeZoom = 14

// keepLand stops the map going blank while zooming. maps.Style hides each band of zooms
// where the next begins, before the next one's tiles have arrived, leaving only the
// background. Here each band's areas stay, under the closer one, whose tiles each cover
// them with land of their own (see addLand).
func keepLand(tiles string, sources map[string]object, layers *[]object) {
	sources["close"] = object{
		"type": "vector", "tiles": []string{tiles + "/standard/{z}/{x}/{y}.pbf"},
		"minzoom": closeZoom, "maxzoom": closeZoom, "attribution": "Map data © Apple",
	}
	var background any
	var out []object
	land := func(id string, from any) object {
		return object{
			"id": id + "-land", "type": "fill", "source": id, "source-layer": "land", "minzoom": from,
			"paint": object{"fill-color": background, "fill-antialias": false},
		}
	}
	for _, layer := range *layers {
		switch layer["id"] {
		case "background":
			background = layer["paint"].(map[string]any)["background-color"]
			out = append(out, layer)
		case "far-areas":
			delete(layer, "maxzoom")
			out = append(out, layer)
		case "mid-areas":
			delete(layer, "maxzoom")
			out = append(out, land("mid", layer["minzoom"]), layer)
		case "near-areas":
			delete(layer, "maxzoom")
			closer := maps.Clone(layer)
			closer["id"], closer["source"], closer["minzoom"] = "close-areas", "close", closeZoom
			out = append(out, land("near", layer["minzoom"]), layer, land("close", closeZoom), closer)
		default:
			out = append(out, layer)
		}
	}
	*layers = out
}

// addBuildings draws footprints over the land and under the roads and names.
func addBuildings(tiles, tint string, sources map[string]object, layers *[]object) {
	sources["building"] = object{
		"type": "vector", "tiles": []string{tiles + "/building/{z}/{x}/{y}.pbf"},
		"minzoom": buildingZoom, "maxzoom": buildingZoom, "attribution": "Map data © Apple",
	}
	fill, edge := "#e8dfc9", "#cfc3a6"
	if tint == "dark" {
		fill, edge = "#37655f", "#487770"
	}
	at := slices.IndexFunc(*layers, func(l object) bool { return l["type"] == "line" })
	*layers = slices.Insert(*layers, max(at, 0), object{
		"id": "buildings", "type": "fill", "source": "building", "source-layer": "buildings",
		"minzoom": buildingZoom,
		"paint":   object{"fill-color": fill, "fill-outline-color": edge},
	})
}
