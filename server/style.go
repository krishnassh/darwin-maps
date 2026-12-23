package main

import (
	"encoding/json"
	"maps"
	"slices"

	darwin "github.com/krishnassh/darwin-maps-server/maps"
)

type object = map[string]any

// vectorStyle is maps.Style brought closer to how Apple draws its map, with buildings, and
// land that stays while zooming. tiles is where tiles are asked for.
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
	// Many more places than at 15, where maps.Style stops.
	if places, ok := style.Sources["poi"]; ok {
		places["maxzoom"] = placeZoom
	}
	if tint == "dark" {
		paintBackground(style.Layers, darkLand)
		lightenShops(style.Layers)
		darkenStreets(style.Layers)
	} else {
		paintBackground(style.Layers, lightLand)
	}
	keepLand(tiles, style.Sources, &style.Layers)
	widenRoads(style.Layers)
	namesFirst(&style.Layers)
	addBuildings(tiles, tint, style.Sources, &style.Layers)
	addDots(&style.Layers)
	addBorders(tint, &style.Layers)
	return json.Marshal(style)
}

// Apple has places up to zoom 17, but a screenful of those is several more megabytes.
const placeZoom = 16

// The colours of Apple's own map where there is nothing but land. maps.Style has a green for
// the dark one, which shows through the many areas that are only partly opaque.
const (
	lightLand = "#f6f4eb"
	darkLand  = "#374d64"
)

// darkenStreets draws ordinary streets at night as dark as Apple does, where their tiles
// give the greys that Apple's own renderer darkens.
func darkenStreets(layers []object) {
	for _, l := range layers {
		if l["id"] == "road-fill" {
			l["paint"].(map[string]any)["line-color"] = []any{"match", []any{"get", "fill"},
				[]any{
					"rgba(61,77,99,1.000)", "rgba(81,91,111,1.000)", "rgba(82,96,116,1.000)",
					"rgba(88,106,127,1.000)", "rgba(97,111,132,1.000)", "rgba(99,117,141,1.000)",
				}, "#2e343f",
				[]any{"get", "fill"}}
		}
	}
}

// lightenShops draws shopping streets at night as light as Apple does, which is lighter
// than their tiles say. It must come before keepLand, which copies layers.
func lightenShops(layers []object) {
	for _, l := range layers {
		if l["source-layer"] == "areas" {
			l["paint"].(map[string]any)["fill-color"] = []any{"match", []any{"get", "fill"},
				[]any{"rgba(70,70,111,1.000)", "rgba(73,73,117,1.000)"}, "#60607d",
				[]any{"get", "fill"}}
		}
	}
}

func paintBackground(layers []object, colour string) {
	for _, l := range layers {
		if l["id"] == "background" {
			l["paint"] = object{"background-color": colour}
		}
	}
}

// widenRoads makes streets grow as the map comes closer, as Apple's do, where maps.Style
// keeps them one width past zoom 11. The edge of a road stays as thin as it was.
func widenRoads(layers []object) {
	fill := []any{"get", "fillWidth"}
	edge := []any{"max", 0, []any{"-", []any{"get", "casingWidth"}, fill}}
	for _, l := range layers {
		part := ""
		switch l["id"] {
		case "road-fill":
			part = "fill"
		case "road-casing":
			part = "casing"
		default:
			continue
		}
		width := func(times float64) any {
			scaled := []any{"*", times, []any{"get", part + "Width"}}
			if part == "casing" && times > 1 {
				scaled = []any{"+", []any{"*", times, fill}, edge}
			}
			return scaled
		}
		l["paint"].(map[string]any)["line-width"] = []any{"interpolate", []any{"linear"}, []any{"zoom"},
			4, width(0.5), 11, width(1), 14, width(1), 16, width(2), 18, width(4.5)}
	}
}

// namesFirst moves the names of roads, and then above them of districts, to the top, where they are
// placed before all others, so that the many places do not crowd them out.
func namesFirst(layers *[]object) {
	for _, id := range []string{"road-roadnames", "near-places"} {
		at := slices.IndexFunc(*layers, func(l object) bool { return l["id"] == id })
		if at >= 0 {
			names := (*layers)[at]
			*layers = append(slices.Delete(*layers, at, at+1), names)
		}
	}
}

// Apple also has a base tile at this zoom, with finer parks and squares.
const closeZoom = 14

// keepLand stops the map going blank while zooming. maps.Style hides each band of zooms
// where the next begins, before the next one's tiles have arrived, leaving only the
// background. Here each band's areas stay, under the next one, whose tiles each cover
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
		// Each band stays only while the next one could still be arriving, so that the
		// map does not go on downloading tiles hidden under closer ones.
		case "far-areas":
			layer["maxzoom"] = 12
			out = append(out, layer)
		case "mid-areas":
			layer["maxzoom"] = closeZoom
			under := land("mid", layer["minzoom"])
			under["maxzoom"] = closeZoom
			out = append(out, under, layer)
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
	// A light shade over whatever is under it: grey on plain land, sand on shopping streets.
	fill, edge := "rgba(110, 95, 50, 0.08)", "rgba(110, 95, 50, 0.14)"
	if tint == "dark" {
		fill, edge = "rgba(150, 180, 220, 0.25)", "rgba(150, 180, 220, 0.3)"
	}
	at := slices.IndexFunc(*layers, func(l object) bool { return l["type"] == "line" })
	*layers = slices.Insert(*layers, max(at, 0), object{
		"id": "buildings", "type": "fill", "source": "building", "source-layer": "buildings",
		"minzoom": buildingZoom,
		"paint":   object{"fill-color": fill, "fill-outline-color": edge},
	})
}

// From this zoom a place with no room for its icon or name still shows as a dot.
const dotsFrom = 14

// addDots marks every place of interest, under all the names, as Apple's map does. It
// takes no more downloads: the places are already in the tiles.
func addDots(layers *[]object) {
	at := slices.IndexFunc(*layers, func(l object) bool { return l["type"] == "symbol" })
	*layers = slices.Insert(*layers, max(at, 0), object{
		"id": "poi-dots", "type": "circle", "source": "poi", "source-layer": "places",
		"minzoom": dotsFrom,
		"filter":  []any{"has", "icon"},
		"paint": object{
			"circle-color":  []any{"get", "color"},
			"circle-radius": []any{"interpolate", []any{"linear"}, []any{"zoom"}, dotsFrom, 1.5, 17, 3},
		},
	})
}

// addBorders draws the lines between countries and states strongly enough to be seen, as
// Apple does. maps.Style fades them with the roads when zoomed out, and their tiles' colour
// is already a faint one. They are the only see-through purple lines in the road tiles.
func addBorders(tint string, layers *[]object) {
	at := slices.IndexFunc(*layers, func(l object) bool { return l["id"] == "road-fill" })
	if at < 0 {
		return
	}
	rgba := []any{"to-rgba", []any{"to-color", []any{"get", "fill"}}}
	channel := func(i int) any { return []any{"at", i, rgba} }
	more := func(i, than int) any { return []any{">", []any{"-", channel(i), channel(than)}, 30} }
	opacity := 0.65
	if tint == "dark" {
		opacity = 0.9
	}
	*layers = slices.Insert(*layers, at+1, object{
		"id": "borders", "type": "line", "source": "road", "source-layer": "roads",
		"filter": []any{"all", more(0, 1), more(2, 1), []any{"<", channel(3), 1}},
		"layout": object{"line-cap": "round", "line-join": "round"},
		"paint": object{
			"line-color": []any{"rgba", channel(0), channel(1), channel(2), opacity},
			// Their tiles' width is about a pixel, which all but vanishes on a phone.
			"line-width": []any{"interpolate", []any{"linear"}, []any{"zoom"},
				3, 1.2, 6, 2, 12, 3},
		},
	})
}
