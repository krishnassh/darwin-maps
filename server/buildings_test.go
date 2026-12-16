package main

import (
	"testing"

	"github.com/krishnassh/darwin-maps-server/tile"
)

func TestOutlines(t *testing.T) {
	p := func(x, y int) tile.Point { return tile.Point{X: x, Y: y} }
	// A square of two triangles, and a third on its own.
	got := outlines([][3]tile.Point{
		{p(0, 0), p(10, 0), p(10, 10)},
		{p(0, 0), p(10, 10), p(0, 10)},
		{p(20, 0), p(30, 0), p(30, 10)},
	})
	if len(got) != 2 || len(got[0]) != 1 || len(got[0][0]) != 4 || len(got[1][0]) != 3 {
		t.Errorf("want a square and a triangle, got %v", got)
	}
}

func TestBuildingTiles(t *testing.T) {
	if found, err := decodeBuildings(nil); found != nil || err != nil {
		t.Errorf("an empty tile: %v %v", found, err)
	}
	if _, err := decodeBuildings([]byte{200, 0, 0, 0}); err == nil {
		t.Error("damaged data was accepted")
	}
}
