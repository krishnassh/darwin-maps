package main

import "testing"

func TestPlaces(t *testing.T) {
	response := decode[searchResponse](t, `{"mapsResult":[
	 {"place":{"muid":"1","component":[{"type":"COMPONENT_TYPE_ENTITY","value":[{"entity":{"name":[{"stringValue":"No position"}]}}]}]}},
	 {"place":{"component":[{"type":"COMPONENT_TYPE_ADDRESS_OBJECT","value":[{"addressObject":{"shortAddress":"1 Market St"}}]},
	   {"type":"COMPONENT_TYPE_PLACE_INFO","value":[{"placeInfo":{"center":{"lat":1.5,"lng":-2}}}]},
	   {"type":"COMPONENT_TYPE_ENTITY","value":[]}]}},
	 {"place":{"muid":"3","component":[{"type":"COMPONENT_TYPE_ENTITY","value":[{"entity":{"name":[{"stringValue":"Cafe"}]}}]},
	   {"type":"COMPONENT_TYPE_PLACE_INFO","value":[{"placeInfo":{"center":{"lat":3,"lng":4}}}]}]}}]}`)

	got := places(response, 10)
	want := []place{
		// An address has no name or ID of its own.
		{ID: "1.5,-2", Name: "1 Market St", Address: "1 Market St", Lat: 1.5, Lon: -2},
		{ID: "3", Name: "Cafe", Lat: 3, Lon: 4},
	}
	if len(got) != len(want) || got[0] != want[0] || got[1] != want[1] {
		t.Errorf("got %+v, want %+v", got, want)
	}
	if limited := places(response, 1); len(limited) != 1 {
		t.Errorf("limit 1 gave %d places", len(limited))
	}
	if empty := places(searchResponse{}, 5); empty == nil || len(empty) != 0 {
		t.Errorf("no results should be [], got %#v", empty)
	}
}
