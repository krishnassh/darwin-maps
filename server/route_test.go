package main

import (
	"encoding/json"
	"regexp"
	"testing"
	"time"
)

func decode[T any](t *testing.T, text string) T {
	t.Helper()
	var value T
	if err := json.Unmarshal([]byte(text), &value); err != nil {
		t.Fatal(err)
	}
	return value
}

func TestArrow(t *testing.T) {
	for _, c := range []struct{ kind, side, want string }{
		{"LEFT_TURN", "", "LEFT_TURN"},
		{"RIGHT_TURN", "", "RIGHT_TURN"},
		{"SLIGHT_LEFT_TURN", "", "SLIGHT_LEFT"},
		{"SLIGHT_RIGHT_TURN", "", "SLIGHT_RIGHT"},
		{"SHARP_LEFT_TURN", "", "SHARP_LEFT"},
		{"KEEP_RIGHT", "", "KEEP_RIGHT"},
		{"U_TURN", "", "U_TURN"},
		{"HIGHWAY_OFF_RAMP_LEFT", "RIGHT_SIDE", "RAMP_LEFT"},
		{"OFF_RAMP", "RIGHT_SIDE", "RAMP_RIGHT"},
		{"OFF_RAMP", "LEFT_SIDE", "RAMP_LEFT"},
		{"STRAIGHT_AHEAD", "", "STRAIGHT"},
		{"START_ROUTE", "", "STRAIGHT"},
		{"ARRIVE_AT_DESTINATION_LEFT", "", "ARRIVE"},
		{"ARRIVE_END_OF_NAVIGATION", "", "ARRIVE"},
	} {
		if got := arrow(c.kind, c.side); got != c.want {
			t.Errorf("arrow(%q, %q) = %q, want %q", c.kind, c.side, got, c.want)
		}
	}
}

func TestText(t *testing.T) {
	for _, c := range []struct{ command, want string }{
		{`{}`, ""},
		{`{"formatString":["Turn left onto 4th St"]}`, "Turn left onto 4th St"},
		{`{"formatString":["Take exit {n}"],"formatArgument":[{"token":"{n}","valInt1":2}]}`, "Take exit 2"},
		{`{"formatString":["Onto {road}"],"formatArgument":[{"token":"{road}","stringSubstituteData":{"stringValue":"King St"}}]}`, "Onto King St"},
		{`{"formatString":["Arrive {unknown} now"]}`, "Arrive now"},
	} {
		if got := text(decode[command](t, c.command)); got != c.want {
			t.Errorf("text(%s) = %q, want %q", c.command, got, c.want)
		}
	}
}

// Two legs, so that the second leg's step positions have to be shifted.
const twoLegs = `{"waypointRoute":[{"transportType":"BICYCLE","distanceMeters":500,"traversalTimes":{"estimatedSeconds":90},
 "routeLeg":[
  {"routePlanningInfo":{"routePlanningDescription":{"routeDescription":{"formatString":["Mostly flat"]}}},
   "decodedPathLeg":[{"location":{"lat":1,"lng":2}},{"location":{"lat":3,"lng":4}}],
   "step":[{"maneuverType":"LEFT_TURN","stepEndPointIndex":1,"instructionSet":{"cyclingListInstruction":{"normalCommand":[{"formatString":["First"]}]}}}]},
  {"decodedPathLeg":[{"location":{"lat":5,"lng":6}},{"location":{"lat":7,"lng":8}}],
   "step":[{"maneuverType":"ARRIVE_AT_DESTINATION_LEFT","maneuverStartPointIndex":1,"instructionSet":{"drivingWalkingListInstruction":{"normalCommand":[{"formatString":["Second"]}]}}}]}]}]}`

func TestRoutes(t *testing.T) {
	got, err := json.Marshal(routes(decode[directionResponse](t, twoLegs), "cycling"))
	if err != nil {
		t.Fatal(err)
	}
	want := `[{"distance":500,"duration":90,"note":"Mostly flat","geometry":[[2,1],[4,3],[6,5],[8,7]],` +
		`"steps":[{"at":1,"type":"LEFT_TURN","instruction":"First"},{"at":3,"type":"ARRIVE","instruction":"Second"}]}]`
	if string(got) != want {
		t.Errorf("got  %s\nwant %s", got, want)
	}
}

func TestRoutesDropsUnusable(t *testing.T) {
	for name, response := range map[string]string{
		"nothing":        `{}`,
		"another mode":   twoLegs,
		"a single point": `{"waypointRoute":[{"transportType":"AUTOMOBILE","routeLeg":[{"decodedPathLeg":[{"location":{"lat":1,"lng":2}}]}]}]}`,
	} {
		got := routes(decode[directionResponse](t, response), "driving")
		// Empty, not nil: the app needs [] rather than null.
		if got == nil || len(got) != 0 {
			t.Errorf("%s: got %#v", name, got)
		}
	}
}

func TestRouteRequest(t *testing.T) {
	now := time.Date(2026, 12, 16, 14, 30, 0, 0, time.FixedZone("IST", 19800))
	request := routeRequest(latLng{10, 20}, latLng{30, 40}, "walking", "", now)
	data, err := json.Marshal(request)
	if err != nil {
		t.Fatal(err)
	}
	got := decode[struct {
		Locations []struct {
			Location struct{ Latitude, Longitude float64 }
		}
		Dirflg         string
		ClientTimeInfo struct {
			ClientTimezoneOffset             float64
			ClientHourOfDay, ClientDayOfWeek int
		}
		AnalyticMetadata struct {
			ServiceTag struct{ Tag string }
		}
	}](t, string(data))

	if got.Dirflg != "walking" || len(got.Locations) != 2 || got.Locations[0].Location.Latitude != 10 || got.Locations[1].Location.Longitude != 40 {
		t.Errorf("wrong journey: %s", data)
	}
	if c := got.ClientTimeInfo; c.ClientTimezoneOffset != 5.5 || c.ClientHourOfDay != 14 || c.ClientDayOfWeek != 3 {
		t.Errorf("wrong time: %+v", c)
	}
	if tag := got.AnalyticMetadata.ServiceTag.Tag; !regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`).MatchString(tag) {
		t.Errorf("not a UUID: %q", tag)
	}
}
