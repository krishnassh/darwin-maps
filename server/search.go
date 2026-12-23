package main

import (
	"context"
	"crypto/rand"
	"fmt"
)

var categories = map[string]string{
	"restaurants": "restaurants",
	"coffee":      "coffee",
	"gas":         "gas stations",
	"hotels":      "hotels",
	"groceries":   "grocery stores",
	"parking":     "parking",
}

type latLng struct {
	Lat float64 `json:"lat"`
	Lng float64 `json:"lng"`
}

// shown is a place as it is listed under the search box.
type shown struct {
	Muid        string  `json:"muid"`
	OpaqueGeoID string  `json:"opaqueGeoId"`
	Center      *latLng `json:"center"`
}

type line struct {
	Line string `json:"line"`
}

type searchResponse struct {
	// The suggestions as the web page lists them, best first.
	GlobalResult struct {
		AutocompleteResult struct {
			Sections []struct {
				Entries []struct {
					HighlightMain  line   `json:"highlightMain"`
					HighlightExtra line   `json:"highlightExtra"`
					Business       *shown `json:"business"`
					Address        *shown `json:"address"`
				} `json:"entries"`
			} `json:"sections"`
		} `json:"autocompleteResult"`
	} `json:"globalResult"`
	// The places in full, in no useful order for a typed search.
	MapsResult []struct {
		Place struct {
			Muid      string `json:"muid"`
			Component []struct {
				Type  string `json:"type"`
				Value []struct {
					Entity struct {
						Name []struct {
							StringValue string `json:"stringValue"`
						} `json:"name"`
					} `json:"entity"`
					AddressObject struct {
						ShortAddress string   `json:"shortAddress"`
						Lines        []string `json:"formattedAddressLines"`
					} `json:"addressObject"`
					PlaceInfo struct {
						Center *latLng `json:"center"`
					} `json:"placeInfo"`
				} `json:"value"`
			} `json:"component"`
		} `json:"place"`
	} `json:"mapsResult"`
}

type place struct {
	ID      string  `json:"id"`
	Name    string  `json:"name"`
	Address string  `json:"address,omitempty"`
	Lat     float64 `json:"lat"`
	Lon     float64 `json:"lon"`
}

// search asks the endpoint behind the web page's suggestions, which answers with whole places.
// The page's own search endpoint only answers a browser that has passed Apple's check for bots.
func (a apple) search(ctx context.Context, query string, near *latLng, lang string, limit int) ([]place, error) {
	// The endpoint insists on an area. Without one to favour, give it the world.
	centre, span := latLng{}, map[string]float64{"latitudeDelta": 180, "longitudeDelta": 360}
	if near != nil {
		centre, span = *near, map[string]float64{"latitudeDelta": 0.05, "longitudeDelta": 0.05}
	}
	body := map[string]any{
		"q": query, "dcc": "US", "latlong": centre, "span": span,
		// And on an ID for the request.
		"analyticMetadata": map[string]any{"serviceTag": map[string]string{"tag": rand.Text()}},
	}
	var response searchResponse
	if err := a.post(ctx, "/data/search-autocomplete", lang, body, &response); err != nil {
		return nil, err
	}
	return places(response, limit), nil
}

// places lists what was found: the suggestions in their order, then any other places.
func places(response searchResponse, limit int) []place {
	full := fullPlaces(response)
	byID := map[string]place{}
	for _, p := range full {
		byID[p.ID] = p
	}
	found := []place{}
	listed := map[string]bool{}
	add := func(p place) {
		if p.Name != "" && !listed[p.ID] && len(found) < limit {
			listed[p.ID] = true
			found = append(found, p)
		}
	}
	for _, section := range response.GlobalResult.AutocompleteResult.Sections {
		for _, entry := range section.Entries {
			// Entries that are only words to search for have neither.
			at := entry.Business
			if at == nil {
				at = entry.Address
			}
			if at == nil || at.Center == nil {
				continue
			}
			id := at.Muid
			if id == "" {
				id = at.OpaqueGeoID
			}
			if id == "" {
				id = fmt.Sprintf("%g,%g", at.Center.Lat, at.Center.Lng)
			}
			address := entry.HighlightExtra.Line
			if address == "" {
				address = byID[id].Address
			}
			add(place{id, entry.HighlightMain.Line, address, at.Center.Lat, at.Center.Lng})
		}
	}
	for _, p := range full {
		add(p)
	}
	return found
}

func fullPlaces(response searchResponse) []place {
	found := []place{}
	for _, result := range response.MapsResult {
		var name, address, street string
		var center *latLng
		for _, c := range result.Place.Component {
			if len(c.Value) == 0 {
				continue
			}
			v := c.Value[0]
			switch c.Type {
			case "COMPONENT_TYPE_ENTITY":
				if len(v.Entity.Name) > 0 {
					name = v.Entity.Name[0].StringValue
				}
			case "COMPONENT_TYPE_ADDRESS_OBJECT":
				address = v.AddressObject.ShortAddress
				if len(v.AddressObject.Lines) > 0 {
					street = v.AddressObject.Lines[0]
				}
			case "COMPONENT_TYPE_PLACE_INFO":
				center = v.PlaceInfo.Center
			}
		}
		// An address is called by its first line.
		if name == "" {
			name = street
		}
		if name == "" {
			name = address
		}
		if center == nil {
			continue
		}
		id := result.Place.Muid
		if id == "" {
			id = fmt.Sprintf("%g,%g", center.Lat, center.Lng)
		}
		found = append(found, place{id, name, address, center.Lat, center.Lng})
	}
	return found
}
