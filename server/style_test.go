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
	for _, l := range style.Layers {
		ids = append(ids, l["id"].(string))
		// Areas are what is left on screen while closer tiles load.
		if l["source-layer"] == "areas" && l["maxzoom"] != nil {
			t.Errorf("%s is hidden before the next band has loaded", l["id"])
		}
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
