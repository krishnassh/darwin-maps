package main

import (
	"errors"
	"testing"

	"github.com/krishnassh/darwin-maps-server/maps"
	"github.com/krishnassh/darwin-maps-server/tile"
)

func TestJoinPlaces(t *testing.T) {
	const e = tile.Extent
	var quarters [4]tile.Tile
	for i := range quarters {
		quarters[i].Labels = []tile.Label{{Line: []tile.Point{{X: e / 2, Y: e / 2}}}}
	}
	got := joinPlaces(quarters).Labels
	for i, want := range []tile.Point{{X: e / 4, Y: e / 4}, {X: 3 * e / 4, Y: e / 4}, {X: e / 4, Y: 3 * e / 4}, {X: 3 * e / 4, Y: 3 * e / 4}} {
		if len(got) != 4 || got[i].Line[0] != want {
			t.Fatalf("got %+v, want %v at %d", got, want, i)
		}
	}
}

func TestPlaceAddress(t *testing.T) {
	for _, bad := range [][2]any{{"blue", 0}, {"light", -1}, {"light", 1 << 14}} {
		_, err := new(detail).Tile(t.Context(), bad[0].(string), "poi", 14, bad[1].(int), 0)
		if !errors.Is(err, maps.ErrAddress) {
			t.Errorf("%v: %v", bad, err)
		}
	}
}
