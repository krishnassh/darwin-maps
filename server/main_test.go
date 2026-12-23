package main

import (
	"compress/gzip"
	"io"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"testing"
)

// Cut down from responses that the page received.
const searchJSON = `{"mapsResult":[{"place":{"muid":"42","component":[
 {"type":"COMPONENT_TYPE_ENTITY","value":[{"entity":{"name":[{"stringValue":"Philz Coffee"}]}}]},
 {"type":"COMPONENT_TYPE_ADDRESS_OBJECT","value":[{"addressObject":{"shortAddress":"5 Embarcadero Center"}}]},
 {"type":"COMPONENT_TYPE_PLACE_INFO","value":[{"placeInfo":{"center":{"lat":37.79,"lng":-122.39}}}]}]}}]}`

const directionJSON = `{"waypointRoute":[{"transportType":"AUTOMOBILE","name":[{"name":"Folsom St"}],"distanceMeters":300,
 "traversalTimes":{"estimatedSeconds":60},
 "routePlanningInfo":{"routePlanningDescription":{"routeDescription":{"formatString":["Fastest"]}}},
 "routeLeg":[{"decodedPathLeg":[{"location":{"lat":37,"lng":-122}},{"location":{"lat":37.001,"lng":-122}}],
 "step":[{"maneuverType":"START_ROUTE","instructionSet":{"drivingWalkingSignInstruction":{}}},
  {"maneuverType":"RIGHT_TURN","maneuverStartPointIndex":1,"instructionSet":{"drivingWalkingListInstruction":{"normalCommand":[{"formatString":["Turn right"]}]}}}]}]}]}`

func TestServer(t *testing.T) {
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		switch {
		case strings.Contains(string(body), "broken"):
			http.Error(w, "nope", http.StatusInternalServerError)
		case r.URL.Path == "/data/search-autocomplete":
			io.WriteString(w, searchJSON)
		default:
			io.WriteString(w, directionJSON)
		}
	}))
	defer upstream.Close()
	server := httptest.NewServer(handler(apple{upstream.URL, upstream.Client()}, nil, nil))
	defer server.Close()

	for _, c := range []struct {
		path   string
		status int
		want   string
	}{
		{"/v1/search?category=coffee&near=37.7,-122.4", 200, `"places":[{"id":"42","name":"Philz Coffee","address":"5 Embarcadero Center","lat":37.79,"lon":-122.39}]`},
		{"/v1/route?from=37,-122&to=37.001,-122&mode=driving", 200, `"note":"Fastest","geometry":[[-122,37],[-122,37.001]],"steps":[{"at":1,"type":"RIGHT_TURN","instruction":"Turn right"}]`},
		{"/v1/route?from=37,-122&to=37.001,-122&mode=cycling", 200, `{"routes":[]}`},
		{"/v1/styles", 200, `"id":"default"`},
		{"/v1/search?category=coffee", 400, `"error"`},
		{"/v1/route?from=NaN,1&to=1,1&mode=driving", 400, `"error"`},
		{"/v1/search?q=broken", 502, `"error"`},
		{"/nope", 404, `"error"`},
	} {
		res, err := http.Get(server.URL + c.path)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(res.Body)
		res.Body.Close()
		if res.StatusCode != c.status || !strings.Contains(string(body), c.want) {
			t.Errorf("%s: %d %s", c.path, res.StatusCode, body)
		}
	}
}

func TestCoordinate(t *testing.T) {
	if got, ok := coordinate("-37.5,144.25"); !ok || got != (latLng{-37.5, 144.25}) {
		t.Errorf("got %v %v", got, ok)
	}
	for _, bad := range []string{"", "1", ",", "1,", "a,b", "91,0", "0,181", "NaN,0", "0,Inf", "1,2,3"} {
		if _, ok := coordinate(bad); ok {
			t.Errorf("%q was accepted", bad)
		}
	}
}

// What the server asks Apple for.
func TestRequestsToApple(t *testing.T) {
	var path, language, agent, body string
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		data, _ := io.ReadAll(r.Body)
		path, language, agent, body = r.URL.Path, r.Header.Get("Accept-Language"), r.Header.Get("User-Agent"), string(data)
		io.WriteString(w, `{}`)
	}))
	defer upstream.Close()
	server := httptest.NewServer(handler(apple{upstream.URL, upstream.Client()}, nil, nil))
	defer server.Close()
	get := func(query string) {
		res, err := http.Get(server.URL + query)
		if err != nil {
			t.Fatal(err)
		}
		res.Body.Close()
	}

	get("/v1/search?category=gas&near=1,2&lang=fr-FR")
	if path != "/data/search-autocomplete" || language != "fr-FR" || !strings.HasPrefix(agent, "Mozilla/5.0") {
		t.Errorf("sent %s, %s, %s", path, language, agent)
	}
	// Each request has an ID of its own.
	tag := regexp.MustCompile(`"tag":"[A-Z2-7]{26}"`)
	if want := `{"analyticMetadata":{"serviceTag":{ID}},"dcc":"US","latlong":{"lat":1,"lng":2},"q":"gas stations","span":{"latitudeDelta":0.05,"longitudeDelta":0.05}}`; tag.ReplaceAllString(body, "ID") != want {
		t.Errorf("sent %s, want %s", body, want)
	}
	get("/v1/search?q=ferry&lang=%0Abad")
	world := `{"analyticMetadata":{"serviceTag":{ID}},"dcc":"US","latlong":{"lat":0,"lng":0},"q":"ferry","span":{"latitudeDelta":180,"longitudeDelta":360}}`
	if language != "en-US" || tag.ReplaceAllString(body, "ID") != world {
		t.Errorf("sent %s %s", language, body)
	}
}

func TestAppleFailures(t *testing.T) {
	for name, c := range map[string]struct {
		status int
		body   string
		want   string
	}{
		"refusal":        {403, "go away", "/data/search-autocomplete answered 403 Forbidden: go away"},
		"a page instead": {200, "<!doctype html>\n<title>Maps</title>", "sent text/html; charset=utf-8 instead of data"},
	} {
		upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.WriteHeader(c.status)
			io.WriteString(w, c.body)
		}))
		_, err := apple{upstream.URL, upstream.Client()}.search(t.Context(), "x", nil, "en-US", 1)
		upstream.Close()
		if err == nil || !strings.Contains(err.Error(), c.want) {
			t.Errorf("%s: got %v, want it to mention %q", name, err, c.want)
		}
	}
}

func TestGzip(t *testing.T) {
	request := httptest.NewRequest("GET", "/v1/styles", nil)
	request.Header.Set("Accept-Encoding", "gzip")
	response := httptest.NewRecorder()
	handler(apple{}, nil, nil).ServeHTTP(response, request)

	if got := response.Header().Get("Content-Encoding"); got != "gzip" {
		t.Fatalf("Content-Encoding %q", got)
	}
	reader, err := gzip.NewReader(response.Body)
	if err != nil {
		t.Fatal(err)
	}
	body, err := io.ReadAll(reader)
	if err != nil || !strings.HasPrefix(string(body), `{"styles":[`) {
		t.Errorf("%s %v", body, err)
	}
}
