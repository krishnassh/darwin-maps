package main

import (
	"context"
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

type searchResponse struct {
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
						ShortAddress string `json:"shortAddress"`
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

func (a apple) search(ctx context.Context, query string, near *latLng, lang string, limit int) ([]place, error) {
	body := map[string]any{"q": query, "dcc": "US"}
	if near != nil {
		body["sll"] = near
		body["span"] = map[string]float64{"latitudeDelta": 0.05, "longitudeDelta": 0.05}
	}
	var response searchResponse
	if err := a.post(ctx, "/data/search", lang, body, &response); err != nil {
		return nil, err
	}
	return places(response, limit), nil
}

func places(response searchResponse, limit int) []place {
	found := []place{}
	for _, result := range response.MapsResult {
		var name, address string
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
			case "COMPONENT_TYPE_PLACE_INFO":
				center = v.PlaceInfo.Center
			}
		}
		if name == "" {
			name = address
		}
		if name == "" || center == nil || len(found) == limit {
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
