package main

import (
	"context"
	"fmt"
	"math/rand/v2"
	"regexp"
	"strings"
	"time"
)

var modes = map[string]string{"driving": "AUTOMOBILE", "walking": "WALKING", "cycling": "BICYCLE"}

type command struct {
	FormatString   []string `json:"formatString"`
	FormatArgument []struct {
		Token   string `json:"token"`
		ValInt1 *int   `json:"valInt1"`
		Text    struct {
			StringValue string `json:"stringValue"`
		} `json:"stringSubstituteData"`
	} `json:"formatArgument"`
}

type instructionList struct {
	NormalCommand []command `json:"normalCommand"`
}

type planningInfo struct {
	Description struct {
		Route command `json:"routeDescription"`
	} `json:"routePlanningDescription"`
}

type directionResponse struct {
	WaypointRoute []struct {
		TransportType string `json:"transportType"`
		DrivingSide   string `json:"drivingSide"`
		Name          []struct {
			Name string `json:"name"`
		} `json:"name"`
		DistanceMeters int `json:"distanceMeters"`
		TraversalTimes struct {
			EstimatedSeconds int `json:"estimatedSeconds"`
		} `json:"traversalTimes"`
		PlanningInfo *planningInfo `json:"routePlanningInfo"`
		RouteLeg     []struct {
			PlanningInfo   *planningInfo `json:"routePlanningInfo"`
			DecodedPathLeg []struct {
				Location latLng `json:"location"`
			} `json:"decodedPathLeg"`
			Step []struct {
				ManeuverType            string `json:"maneuverType"`
				ManeuverStartPointIndex *int   `json:"maneuverStartPointIndex"`
				StepEndPointIndex       int    `json:"stepEndPointIndex"`
				// The key depends on the way of travel, e.g. drivingWalkingListInstruction.
				InstructionSet map[string]instructionList `json:"instructionSet"`
			} `json:"step"`
		} `json:"routeLeg"`
	} `json:"waypointRoute"`
}

type step struct {
	At          int    `json:"at"`
	Type        string `json:"type"`
	Instruction string `json:"instruction"`
}

type route struct {
	Name     string       `json:"name,omitempty"`
	Distance int          `json:"distance"`
	Duration int          `json:"duration"`
	Note     string       `json:"note,omitempty"`
	Geometry [][2]float64 `json:"geometry"`
	Steps    []step       `json:"steps"`
}

func (a apple) route(ctx context.Context, from, to latLng, mode, lang, avoid string) ([]route, error) {
	var response directionResponse
	if err := a.post(ctx, "/data/direction", lang, routeRequest(from, to, mode, avoid, time.Now()), &response); err != nil {
		return nil, err
	}
	return routes(response, mode), nil
}

// routeRequest is the page's request without its analytics fields.
func routeRequest(from, to latLng, mode, avoid string, now time.Time) map[string]any {
	location := func(p latLng) map[string]any {
		const pad = 0.00045 // the page puts a box of about 100 m around each end
		return map[string]any{
			"location": map[string]float64{"latitude": p.Lat, "longitude": p.Lng},
			"waypointPlaceInfo": map[string]any{"mapRegion": map[string]any{
				"southLat": p.Lat - pad, "westLng": p.Lng - pad,
				"northLat": p.Lat + pad, "eastLng": p.Lng + pad,
				"mapRegionSourceType": "REV_POINT_PADDED",
			}},
		}
	}
	_, offset := now.Zone()
	appleEpoch := time.Date(2001, 1, 1, 0, 0, 0, 0, time.UTC)
	return map[string]any{
		"locations": []any{location(from), location(to)},
		"dirflg":    mode,
		"userPreferences": map[string]bool{
			"AvoidHighways": strings.Contains(avoid, "highways"),
			"AvoidTolls":    strings.Contains(avoid, "tolls"),
		},
		"clientTimeInfo": map[string]any{
			"clientRequestTime":    int(now.Sub(appleEpoch).Seconds()),
			"clientTimezoneOffset": float64(offset) / 3600,
			"clientHourOfDay":      now.Hour(),
			"clientDayOfWeek":      int(now.Weekday()),
		},
		"analyticMetadata": analytics(now),
		"dcc":              "US",
	}
}

// analytics is the block the web page attaches to say which app is asking. The IDs are
// random for each request.
func analytics(now time.Time) map[string]any {
	hour := int(now.Truncate(time.Hour).Sub(time.Date(2001, 1, 1, 0, 0, 0, 0, time.UTC)).Seconds())
	_, offset := now.Zone()
	return map[string]any{
		"appIdentifier":     "com.apple.MapsWeb",
		"appMajorVersion":   "1",
		"appMinorVersion":   "1.8.293",
		"isInternalInstall": false,
		"isFromAPI":         false,
		"requestTime": map[string]any{
			"timeRoundedToHour":            hour,
			"timezoneOffsetFromGmtInHours": float64(offset) / 3600,
		},
		"serviceTag":        map[string]string{"tag": uuid()},
		"hardwareModel":     "Linux",
		"osVersion":         "Linux",
		"productName":       "Linux",
		"sessionId":         map[string]int64{"high": rand.Int64N(1 << 53), "low": rand.Int64N(1 << 53)},
		"relativeTimestamp": 1,
		"sequenceNumber":    1,
	}
}

func uuid() string {
	return fmt.Sprintf("%08x-%04x-4%03x-%04x-%012x",
		rand.Uint32(), rand.N(0x10000), rand.N(0x1000), 0x8000+rand.N(0x4000), rand.Int64N(1<<48))
}

// arrow turns Apple's manoeuvre names into the app's arrow names.
func arrow(kind, drivingSide string) string {
	if strings.HasPrefix(kind, "ARRIVE") {
		return "ARRIVE"
	}
	if kind == "U_TURN" {
		return "U_TURN"
	}
	side := ""
	if strings.Contains(kind, "LEFT") {
		side = "LEFT"
	} else if strings.Contains(kind, "RIGHT") {
		side = "RIGHT"
	}
	if strings.Contains(kind, "RAMP") {
		if side == "" {
			side = "RIGHT"
			if drivingSide == "LEFT_SIDE" {
				side = "LEFT"
			}
		}
		return "RAMP_" + side
	}
	if side == "" {
		return "STRAIGHT"
	}
	for _, prefix := range []string{"KEEP", "SLIGHT", "SHARP"} {
		if strings.HasPrefix(kind, prefix) {
			return prefix + "_" + side
		}
	}
	return side + "_TURN"
}

var token = regexp.MustCompile(`\{\w+\}`)

// text fills in Apple's "{token}" templates.
func text(c command) string {
	if len(c.FormatString) == 0 {
		return ""
	}
	filled := token.ReplaceAllStringFunc(c.FormatString[0], func(name string) string {
		for _, a := range c.FormatArgument {
			if a.Token != name {
				continue
			}
			if a.Text.StringValue != "" {
				return a.Text.StringValue
			}
			if a.ValInt1 != nil {
				return fmt.Sprint(*a.ValInt1)
			}
		}
		return ""
	})
	return strings.Join(strings.Fields(filled), " ")
}

func routes(response directionResponse, mode string) []route {
	found := []route{}
	for _, w := range response.WaypointRoute {
		// Never pass off a road route as a walking or cycling one.
		if w.TransportType != modes[mode] {
			continue
		}
		r := route{Distance: w.DistanceMeters, Duration: w.TraversalTimes.EstimatedSeconds, Geometry: [][2]float64{}, Steps: []step{}}
		if len(w.Name) > 0 {
			r.Name = w.Name[0].Name
		}
		info := w.PlanningInfo
		for _, leg := range w.RouteLeg {
			if info == nil {
				info = leg.PlanningInfo
			}
			offset := len(r.Geometry)
			for _, p := range leg.DecodedPathLeg {
				r.Geometry = append(r.Geometry, [2]float64{p.Location.Lng, p.Location.Lat})
			}
			for _, s := range leg.Step {
				var instruction string
				for key, list := range s.InstructionSet {
					if strings.HasSuffix(key, "ListInstruction") && len(list.NormalCommand) > 0 {
						instruction = text(list.NormalCommand[0])
					}
				}
				if instruction == "" {
					continue
				}
				at := s.StepEndPointIndex
				if s.ManeuverStartPointIndex != nil {
					at = *s.ManeuverStartPointIndex
				}
				r.Steps = append(r.Steps, step{offset + at, arrow(s.ManeuverType, w.DrivingSide), instruction})
			}
		}
		if len(r.Geometry) < 2 {
			continue
		}
		if info != nil {
			r.Note = text(info.Description.Route)
		}
		found = append(found, r)
	}
	return found
}
