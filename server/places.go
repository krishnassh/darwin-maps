package main

import (
	"context"
	"sync"

	"github.com/krishnassh/darwin-maps-server/maps"
	"github.com/krishnassh/darwin-maps-server/mvt"
	"github.com/krishnassh/darwin-maps-server/tile"
)

// Place tiles at these zooms are filled from the zoom below, where Apple has several times
// as many, so that they show without zooming so far in. Further out there is no shortage.
const aheadFrom, aheadTo = 13, 16

// aheadPlaces is the place tile made of the places in the four tiles one zoom closer.
func (d *detail) aheadPlaces(ctx context.Context, tint string, z, x, y int) ([]byte, error) {
	if tint != "light" && tint != "dark" || x < 0 || y < 0 || x >= 1<<z || y >= 1<<z {
		return nil, maps.ErrAddress
	}
	key, err := d.accessKey()
	if err != nil {
		return nil, err
	}
	var quarters [4]tile.Tile
	var failed [4]error
	var waiting sync.WaitGroup
	for i := range quarters {
		waiting.Go(func() {
			data, err := d.client.WithContext(ctx).Tile(key, tint, "poi", z+1, 2*x+i%2, 2*y+i/2)
			if err != nil {
				failed[i] = redact(err, key)
				return
			}
			// Styled for the zoom it will be seen at.
			quarters[i], failed[i] = tile.Decode(data, z)
		})
	}
	waiting.Wait()
	for _, err := range failed {
		if err != nil {
			return nil, err
		}
	}
	return mvt.Encode(joinPlaces(quarters)), nil
}

// joinPlaces puts the names of four tiles, west to east then north to south, into the one
// tile that covers them.
func joinPlaces(quarters [4]tile.Tile) tile.Tile {
	var whole tile.Tile
	for i, quarter := range quarters {
		for _, label := range quarter.Labels {
			line := make([]tile.Point, len(label.Line))
			for k, p := range label.Line {
				line[k] = tile.Point{X: (p.X + i%2*tile.Extent) / 2, Y: (p.Y + i/2*tile.Extent) / 2}
			}
			label.Line = line
			whole.Labels = append(whole.Labels, label)
		}
	}
	return whole
}
