package main

import (
	"encoding/json"
	"slices"
	"testing"

	"github.com/krishnassh/darwin-maps-server/tile"
)

func TestStyle(t *testing.T) {
	data, err := vectorStyle("https://darwin.internal/tiles", "dark")
	if err != nil {
		t.Fatal(err)
	}
	var style struct {
		Sources map[string]object `json:"sources"`
		Layers  []object          `json:"layers"`
	}
	if err := json.Unmarshal(data, &style); err != nil {
		t.Fatal(err)
	}
	if got := style.Sources["poi"]["maxzoom"]; got != float64(placeZoom) {
		t.Errorf("places stop at zoom %v", got)
	}
	var ids []string
	until := map[string]any{}
	for _, l := range style.Layers {
		ids = append(ids, l["id"].(string))
		if l["source-layer"] == "areas" {
			until[l["id"].(string)] = l["maxzoom"]
		}
	}
	// Each band is left on screen for two zooms under the next, while that loads.
	for id, zoom := range map[string]any{"far-areas": 12.0, "mid-areas": 14.0, "near-areas": nil} {
		if until[id] != zoom {
			t.Errorf("%s is drawn until %v, want %v", id, until[id], zoom)
		}
	}
	if !slices.Contains(ids, "poi-dots") {
		t.Error("places with no room have no dot")
	}
	want := []string{"background", "far-areas", "mid-land", "mid-areas", "near-land", "near-areas",
		"close-land", "close-areas", "buildings"}
	if !slices.Equal(ids[:min(len(ids), len(want))], want) {
		t.Errorf("layers begin %v, want %v", ids, want)
	}
}

func TestLand(t *testing.T) {
	areas := vectorLayer("areas", protoField(nil, 2, polygon([][]tile.Point{{{X: 0, Y: 0}, {X: 9, Y: 0}, {X: 9, Y: 9}}})))
	if got := addLand(areas); len(got) <= len(areas) {
		t.Error("a tile with areas got no land")
	}
	if got := addLand(nil); len(got) != 0 {
		t.Error("an empty tile got land")
	}
}
