package main

import (
	"encoding/json"
	"slices"

	"github.com/krishnassh/darwin-maps-server/maps"
)

type object = map[string]any

// vectorStyle is maps.Style with the buildings added. tiles is where tiles are asked for.
func vectorStyle(tiles, tint string) ([]byte, error) {
	data, err := maps.Style(tiles, tint)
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
	addBuildings(tiles, tint, style.Sources, &style.Layers)
	return json.Marshal(style)
}

// addBuildings draws footprints over the land and under the roads and names.
func addBuildings(tiles, tint string, sources map[string]object, layers *[]object) {
	sources["building"] = object{
		"type": "vector", "tiles": []string{tiles + "/building/{z}/{x}/{y}.pbf"},
		"minzoom": buildingZoom, "maxzoom": buildingZoom, "attribution": "Map data © Apple",
	}
	fill, edge := "#e8dfc9", "#cfc3a6"
	if tint == "dark" {
		fill, edge = "#41706c", "#5a8984"
	}
	at := slices.IndexFunc(*layers, func(l object) bool { return l["type"] == "line" })
	*layers = slices.Insert(*layers, max(at, 0), object{
		"id": "buildings", "type": "fill", "source": "building", "source-layer": "buildings",
		"minzoom": buildingZoom,
		"paint":   object{"fill-color": fill, "fill-outline-color": edge},
	})
}
