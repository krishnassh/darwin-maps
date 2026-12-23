package main

import (
	"bytes"
	"context"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/krishnassh/darwin-maps-server/mapkit"
	"github.com/krishnassh/darwin-maps-server/maps"
	"github.com/krishnassh/darwin-maps-server/tile"
)

// Apple has footprints at this zoom wherever it has them at all.
const buildingZoom = 15

// detail is the maps.Maps tile source with what it leaves out: a tile of its own for
// buildings, and land under each base tile.
type detail struct {
	*maps.Maps
	client *mapkit.Client
	// Holds a value for each building tile being fetched.
	fetching chan struct{}

	mu      sync.Mutex
	key     string
	expires time.Time
}

func newDetail() *detail {
	return &detail{Maps: maps.New(), client: mapkit.NewClient(), fetching: make(chan struct{}, 2)}
}

func (d *detail) Tile(ctx context.Context, tint, kind string, z, x, y int) ([]byte, error) {
	if kind == "poi" && z >= aheadFrom && z <= aheadTo {
		return d.aheadPlaces(ctx, tint, z, x, y)
	}
	if kind != "building" {
		data, err := d.Maps.Tile(ctx, tint, kind, z, x, y)
		if err == nil && kind == "standard" {
			data = addLand(data)
		}
		return data, err
	}
	if z != buildingZoom || x < 0 || y < 0 || x >= 1<<z || y >= 1<<z {
		return nil, maps.ErrAddress
	}
	// Buildings are several times the size of other tiles. Only a few are fetched at once,
	// so that they do not hold up the land, roads and names.
	select {
	case d.fetching <- struct{}{}:
		defer func() { <-d.fetching }()
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	key, err := d.accessKey()
	if err != nil {
		return nil, err
	}
	data, err := d.client.WithContext(ctx).Tile(key, "light", kind, z, x, y)
	if err != nil {
		return nil, redact(err, key)
	}
	found, err := decodeBuildings(data)
	if err != nil {
		return nil, err
	}
	return encodeBuildings(found), nil
}

func (d *detail) accessKey() (string, error) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if time.Until(d.expires) > time.Minute {
		return d.key, nil
	}
	token, err := d.client.FetchToken()
	if err != nil {
		return "", err
	}
	keys, err := d.client.Bootstrap(token)
	if err != nil {
		return "", err
	}
	// The key starts with the Unix time it expires at.
	prefix, _, _ := strings.Cut(keys.AccessKey, "_")
	unix, err := strconv.ParseInt(prefix, 10, 64)
	if err != nil {
		unix = time.Now().Add(10 * time.Minute).Unix()
	}
	d.key, d.expires = keys.AccessKey, time.Unix(unix, 0)
	return d.key, nil
}

// redacted is an error with the access key, which can be in a request's address, taken out.
type redacted string

func (r redacted) Error() string { return string(r) }

func redact(err error, key string) error {
	text := string(bytes.ReplaceAll([]byte(err.Error()), []byte(key), []byte("REDACTED")))
	escaped := strings.NewReplacer("=", "%3D", "+", "%2B", "/", "%2F").Replace(key)
	return redacted(strings.ReplaceAll(text, escaped, "REDACTED"))
}

// addLand adds to a base tile that has areas a "land" layer covering all of it, which hides
// the coarser tile the map keeps underneath until this one has arrived. A tile without
// areas is left as it is, so that the coarser one still shows.
func addLand(data []byte) []byte {
	// "areas" is the name of the first layer of a tile that has any.
	if !bytes.Contains(data[:min(len(data), 16)], []byte("areas")) {
		return data
	}
	const e = tile.Extent
	square := []tile.Point{{X: 0, Y: 0}, {X: e, Y: 0}, {X: e, Y: e}, {X: 0, Y: e}}
	return append(data, vectorLayer("land", protoField(nil, 2, polygon([][]tile.Point{square})))...)
}
