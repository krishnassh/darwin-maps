package main

// Apple's "building" tiles are FlatBuffers laid out like its other tiles. The footprints are
// their areas, which tile.Decode leaves out because their styles have no fill colour. (The
// same tiles hold 3D models of some landmarks, which are not read.)

import (
	"encoding/binary"
	"fmt"

	"github.com/krishnassh/darwin-maps-server/tile"
)

const (
	rootResources = 1
	rootAreas     = 5
	// In the resources, the lists of buffers.
	resourceIndices = 0
	resourcePoints  = 2
	// In an area.
	areaPointBuffer = 0
	areaIndexBuffer = 1
	areaFirstPoint  = 2
	areaFirstIndex  = 4
	areaIndexCount  = 5
)

var le = binary.LittleEndian

// flat is one table of a FlatBuffers buffer. Reads outside the buffer panic;
// decodeBuildings recovers.
type flat struct {
	b   []byte
	pos int
}

// field returns the position of field i, or 0 if it is absent.
func (t flat) field(i int) int {
	vtable := t.pos - int(int32(le.Uint32(t.b[t.pos:])))
	if 4+2*i >= int(le.Uint16(t.b[vtable:])) {
		return 0
	}
	if off := int(le.Uint16(t.b[vtable+4+2*i:])); off != 0 {
		return t.pos + off
	}
	return 0
}

// at follows the offset stored at pos.
func (t flat) at(pos int) flat { return flat{t.b, pos + int(le.Uint32(t.b[pos:]))} }

// tables returns the tables listed in field i.
func (t flat) tables(i int) []flat {
	p := t.field(i)
	if p == 0 {
		return nil
	}
	list := t.at(p).pos
	out := make([]flat, le.Uint32(t.b[list:]))
	for k := range out {
		out[k] = t.at(list + 4 + 4*k)
	}
	return out
}

func (t flat) u8(i int) int {
	if p := t.field(i); p != 0 {
		return int(t.b[p])
	}
	return 0
}

func (t flat) i32(i int) int {
	if p := t.field(i); p != 0 {
		return int(int32(le.Uint32(t.b[p:])))
	}
	return 0
}

// buffers returns the byte strings of the tables listed in field i.
func (t flat) buffers(i int) [][]byte {
	var out [][]byte
	for _, b := range t.tables(i) {
		v := b.at(b.field(0)).pos
		out = append(out, b.b[v+4:v+4+int(le.Uint32(b.b[v:]))])
	}
	return out
}

// decodeBuildings returns the outlines in a tile, each its outer ring followed by its holes.
func decodeBuildings(data []byte) (out [][][]tile.Point, err error) {
	if len(data) == 0 {
		return nil, nil
	}
	defer func() {
		if r := recover(); r != nil {
			out, err = nil, fmt.Errorf("decode buildings: malformed data: %v", r)
		}
	}()
	top := flat{data, 0}.at(0)
	section := top.field(rootResources)
	if section == 0 {
		return nil, nil
	}
	resources := top.at(section)
	indices, points := resources.buffers(resourceIndices), resources.buffers(resourcePoints)

	for _, a := range top.tables(rootAreas) {
		list, at := indices[a.u8(areaIndexBuffer)], points[a.u8(areaPointBuffer)]
		first, base := a.i32(areaFirstIndex), a.i32(areaFirstPoint)
		var triangles [][3]tile.Point
		for i := first; i+3 <= first+a.i32(areaIndexCount); i += 3 {
			var t [3]tile.Point
			for k := range t {
				p := at[4*(base+int(le.Uint16(list[2*(i+k):]))):]
				// Packed as in Apple's other tiles: a flag in the top bit, a bias, y up.
				t[k] = tile.Point{
					X: int(le.Uint16(p)&0x7fff) - 8191,
					Y: tile.Extent - (int(le.Uint16(p[2:])&0x7fff) - 8191),
				}
			}
			switch turn := area(t[:]); {
			case turn == 0:
				continue
			case turn < 0:
				t[1], t[2] = t[2], t[1]
			}
			triangles = append(triangles, t)
		}
		out = append(out, outlines(triangles)...)
	}
	return out, nil
}

// area is twice the signed area of a ring, positive for an outer ring in a map tile.
func area(ring []tile.Point) int {
	sum := 0
	for i, a := range ring {
		b := ring[(i+1)%len(ring)]
		sum += a.X*b.Y - b.X*a.Y
	}
	return sum
}

type edge struct{ from, to tile.Point }

// outlines joins triangles that share edges, giving for each joined shape its outer ring
// followed by its holes. The triangles must all turn the same way.
func outlines(triangles [][3]tile.Point) [][][]tile.Point {
	parent := make([]int, len(triangles))
	for i := range parent {
		parent[i] = i
	}
	var find func(int) int
	find = func(i int) int {
		if parent[i] != i {
			parent[i] = find(parent[i])
		}
		return parent[i]
	}
	// The edges no other triangle runs along, and whose each is.
	open := map[edge]int{}
	var order []edge
	for i, t := range triangles {
		for k := range t {
			e := edge{t[k], t[(k+1)%3]}
			if e.from == e.to {
				continue
			}
			if other, ok := open[edge{e.to, e.from}]; ok {
				delete(open, edge{e.to, e.from})
				parent[find(i)] = find(other)
				continue
			}
			open[e] = i
			order = append(order, e)
		}
	}

	next := map[tile.Point][]tile.Point{}
	for _, e := range order {
		if _, ok := open[e]; ok {
			next[e.from] = append(next[e.from], e.to)
		}
	}
	shapes := map[int][][]tile.Point{}
	var shapeOrder []int
	for _, e := range order {
		owner, ok := open[e]
		if !ok || len(next[e.from]) == 0 {
			continue
		}
		var ring []tile.Point
		for at := e.from; len(next[at]) > 0; {
			ring = append(ring, at)
			to := next[at][0]
			next[at] = next[at][1:]
			at = to
			if at == e.from {
				break
			}
		}
		if len(ring) < 3 || area(ring) == 0 {
			continue
		}
		id := find(owner)
		if shapes[id] == nil {
			shapeOrder = append(shapeOrder, id)
		}
		if area(ring) > 0 {
			shapes[id] = append([][]tile.Point{ring}, shapes[id]...)
		} else {
			shapes[id] = append(shapes[id], ring)
		}
	}
	var out [][][]tile.Point
	for _, id := range shapeOrder {
		if area(shapes[id][0]) > 0 {
			out = append(out, shapes[id])
		}
	}
	return out
}

// encodeBuildings writes a Mapbox Vector Tile with a "buildings" layer.
func encodeBuildings(list [][][]tile.Point) []byte {
	var features []byte
	for _, rings := range list {
		features = protoField(features, 2, polygon(rings))
	}
	return vectorLayer("buildings", features)
}

// polygon writes a feature of rings, the outer one first.
func polygon(rings [][]tile.Point) []byte {
	var shape []byte
	var last tile.Point
	to := func(p tile.Point) {
		shape = binary.AppendVarint(binary.AppendVarint(shape, int64(p.X-last.X)), int64(p.Y-last.Y))
		last = p
	}
	for _, ring := range rings {
		shape = binary.AppendUvarint(shape, 1<<3|1) // move to
		to(ring[0])
		shape = binary.AppendUvarint(shape, uint64((len(ring)-1)<<3|2)) // line to
		for _, p := range ring[1:] {
			to(p)
		}
		shape = binary.AppendUvarint(shape, 1<<3|7) // close
	}
	return protoField([]byte{3 << 3, 3}, 4, shape)
}

// vectorLayer writes a Mapbox Vector Tile layer of these features, or nothing for none.
func vectorLayer(name string, features []byte) []byte {
	if len(features) == 0 {
		return []byte{}
	}
	layer := append(protoField(nil, 1, []byte(name)), features...)
	layer = binary.AppendUvarint(append(layer, 5<<3), tile.Extent)
	layer = append(layer, 15<<3, 2) // version
	return protoField(nil, 3, layer)
}

// protoField appends a length-delimited protobuf field.
func protoField(dst []byte, number int, data []byte) []byte {
	dst = binary.AppendUvarint(dst, uint64(number<<3|2))
	dst = binary.AppendUvarint(dst, uint64(len(data)))
	return append(dst, data...)
}
