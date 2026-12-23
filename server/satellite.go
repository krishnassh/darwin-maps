package main

import (
	"encoding/json"

	darwin "github.com/krishnassh/darwin-maps-server/maps"
)

// satelliteStyle is Apple's imagery under the same roads, names and dots as the drawn map.
// The pictures of names that Apple lays over imagery have few of them until very close.
// raster and tiles are where picture and vector tiles are asked for.
func satelliteStyle(raster, tiles string) ([]byte, error) {
	type style struct {
		Version int               `json:"version"`
		Glyphs  string            `json:"glyphs"`
		Sources map[string]object `json:"sources"`
		Layers  []object          `json:"layers"`
	}
	var pictures, drawn style
	data, err := darwin.SatelliteStyle(raster)
	if err != nil {
		return nil, err
	}
	if err := json.Unmarshal(data, &pictures); err != nil {
		return nil, err
	}
	// The dark tint's names are light ones, which read well over imagery.
	if data, err = vectorStyle(tiles, "dark"); err != nil {
		return nil, err
	}
	if err := json.Unmarshal(data, &drawn); err != nil {
		return nil, err
	}

	out := style{Version: 8, Glyphs: drawn.Glyphs, Sources: map[string]object{
		darwin.Imagery: pictures.Sources[darwin.Imagery],
	}}
	for _, layer := range pictures.Layers {
		if layer["id"] == darwin.Imagery {
			out.Layers = append(out.Layers, layer)
		}
	}
	for _, layer := range drawn.Layers {
		switch {
		case layer["id"] == "road-fill":
			// Roads are only traced, so that the ground still shows.
			layer["paint"] = object{"line-color": "#ffffff", "line-opacity": 0.35,
				"line-width": layer["paint"].(map[string]any)["line-width"]}
		case layer["id"] != "borders" && layer["type"] != "symbol" && layer["type"] != "circle":
			continue
		}
		from := layer["source"].(string)
		out.Sources[from] = drawn.Sources[from]
		out.Layers = append(out.Layers, layer)
	}
	return json.Marshal(out)
}
