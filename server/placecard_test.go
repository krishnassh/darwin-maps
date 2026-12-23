package main

import (
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

// Cut down from the page about Tampa.
const placePage = `<html><script id="shell-props" type="application/json">{"initialState":{"placeCache":{"11":{"component":[
{"type":"COMPONENT_TYPE_ENTITY","value":[{"entity":{"name":[{"stringValue":"Tampa"}]}}]},
{"type":"COMPONENT_TYPE_ADDRESS_OBJECT","value":[{"addressObject":{"locationAddress":"Hillsborough County\nFlorida\nUnited States"}}]},
{"type":"COMPONENT_TYPE_PLACE_INFO","value":[{"placeInfo":{"center":{"lat":27.9479,"lng":-82.4573}}}]},
{"type":"COMPONENT_TYPE_FACTOID","value":[{"factoid":{"title":"Population","number":399700,"unit":"UNIT_TYPE_COUNT"}}]},
{"type":"COMPONENT_TYPE_CONTAINMENT_PLACE","value":[{"containmentPlace":{"containmentLine":{"formatString":["City · {s:s}Florida, US{/s:s}"]}}}]},
{"type":"COMPONENT_TYPE_TEXT_BLOCK","value":[{"textBlock":{"title":"Wikipedia","text":"Tampa is a city.","attributionUrl":"https://en.wikipedia.org/wiki/Tampa"}}]},
{"type":"COMPONENT_TYPE_CATEGORIZED_PHOTOS","value":[{"categorizedPhotos":{"categoryName":[{"stringValue":"Sights"}],"photo":[{"photo":{"photoVersion":[{"url":"https://example/600.jpg"}]},"attribution":{"displayName":"Getty Images"}}]}}]},
{"type":"COMPONENT_TYPE_COLLECTION","value":[{"placeCollection":{"displayTitle":[{"stringValue":"Tampa Essentials"}],"collectionId":{"shardedId":{"muid":"15","resultProviderId":9902}},"publisher":{"name":"Local Lists"},"photo":[{"photo":{"photoVersion":[{"url":"https://example/{w}x{h}{c}.{f}","urlType":"URL_TYPE_AMP_TEMPLATE"}]}}]}}]},
{"type":"COMPONENT_TYPE_COLLECTION","value":[{"placeCollection":"odd"}]}
]}}}}</script></html>`

func TestPlaceCard(t *testing.T) {
	page := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Query().Get("auid") != "11" {
			w.Write([]byte(strings.Replace(placePage, `"11"`, `"12"`, 1)))
			return
		}
		w.Write([]byte(placePage))
	}))
	defer page.Close()
	h := handler(apple{page.URL, page.Client()}, nil, json.RawMessage(`[]`))
	get := func(target string) *httptest.ResponseRecorder {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest("GET", target, nil))
		return w
	}

	w := get("/v1/place?id=11")
	var d placeCard
	if err := json.Unmarshal(w.Body.Bytes(), &d); err != nil || w.Code != http.StatusOK {
		t.Fatal(w.Code, w.Body, err)
	}
	if d.Name != "Tampa" || d.Category != "City · Florida, US" || d.Lat != 27.9479 ||
		len(d.Location) != 3 || d.Facts[0] != (fact{"Population", 399700, "count"}) ||
		d.About.Text != "Tampa is a city." || d.Photos[0].Title != "Sights" ||
		len(d.Guides) != 1 || d.Guides[0].Image != "https://example/600x400bb.jpg" ||
		d.Guides[0].URL != "https://maps.apple.com/guides?curated=15&_provider=9902" {
		t.Errorf("%+v", d)
	}
	if code := get("/v1/place?id=13").Code; code != http.StatusNotFound {
		t.Error("a page about another place:", code)
	}
	if code := get("/v1/place?id=1.5,2").Code; code != http.StatusBadRequest {
		t.Error("an id that is not a number:", code)
	}
	if _, err := readPlacePage([]byte("<html></html>"), "11"); err == nil || errors.Is(err, errNoPlace) {
		t.Error("a page without data:", err)
	}
}
