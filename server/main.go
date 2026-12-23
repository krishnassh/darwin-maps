// Command server implements API.md with Apple Maps data.
package main

import (
	"compress/gzip"
	"context"
	"encoding/json"
	"errors"
	"log"
	"math"
	"net/http"
	"os"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var language = regexp.MustCompile(`^[a-z]{2,3}(-[A-Za-z0-9]{2,4})?$`)

func coordinate(value string) (latLng, bool) {
	latText, lonText, _ := strings.Cut(value, ",")
	lat, latErr := strconv.ParseFloat(latText, 64)
	lon, lonErr := strconv.ParseFloat(lonText, 64)
	// Written so that NaN fails too.
	ok := latErr == nil && lonErr == nil && math.Abs(lat) <= 90 && math.Abs(lon) <= 180
	return latLng{lat, lon}, ok
}

func reply(w http.ResponseWriter, r *http.Request, status int, body any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Vary", "Accept-Encoding")
	if !strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		w.WriteHeader(status)
		json.NewEncoder(w).Encode(body)
		return
	}
	w.Header().Set("Content-Encoding", "gzip")
	w.WriteHeader(status)
	z := gzip.NewWriter(w)
	defer z.Close()
	json.NewEncoder(z).Encode(body)
}

func fail(w http.ResponseWriter, r *http.Request, status int, message string) {
	reply(w, r, status, map[string]string{"error": message})
}

// handler serves API.md. With no styles given it offers its own.
func handler(a apple, source basemap, styles json.RawMessage) http.Handler {
	mux := http.NewServeMux()
	unavailable := func(w http.ResponseWriter, r *http.Request, err error) {
		log.Print(err)
		fail(w, r, http.StatusBadGateway, "The map service did not answer. Try again.")
	}
	lang := func(r *http.Request) string {
		if value := r.URL.Query().Get("lang"); language.MatchString(value) {
			return value
		}
		return "en-US"
	}

	mux.HandleFunc("GET /v1/styles", func(w http.ResponseWriter, r *http.Request) {
		offered := styles
		if offered == nil {
			offered = builtInStyles(r)
		}
		reply(w, r, http.StatusOK, map[string]any{"styles": offered})
	})

	mux.HandleFunc("GET /v1/search", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		query := q.Get("q")
		if q.Has("category") {
			query = categories[q.Get("category")]
		}
		var near *latLng
		valid := query != "" && (!q.Has("category") || q.Has("near"))
		if q.Has("near") {
			point, ok := coordinate(q.Get("near"))
			near, valid = &point, valid && ok
		}
		if !valid {
			fail(w, r, http.StatusBadRequest, "That search is incomplete.")
			return
		}
		limit, err := strconv.Atoi(q.Get("limit"))
		if err != nil {
			limit = 20
		}
		ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
		defer cancel()
		found, err := a.search(ctx, query, near, lang(r), max(1, min(limit, 50)))
		if err != nil {
			unavailable(w, r, err)
			return
		}
		reply(w, r, http.StatusOK, map[string]any{"places": found})
	})

	mux.HandleFunc("GET /v1/place", func(w http.ResponseWriter, r *http.Request) {
		id := r.URL.Query().Get("id")
		if !placeID.MatchString(id) {
			fail(w, r, http.StatusBadRequest, "That is not a place.")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
		defer cancel()
		found, err := a.placeCard(ctx, id, lang(r))
		if errors.Is(err, errNoPlace) {
			fail(w, r, http.StatusNotFound, "There is nothing more about this place.")
			return
		}
		if err != nil {
			unavailable(w, r, err)
			return
		}
		reply(w, r, http.StatusOK, found)
	})

	mux.HandleFunc("GET /v1/route", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		from, fromOK := coordinate(q.Get("from"))
		to, toOK := coordinate(q.Get("to"))
		mode := q.Get("mode")
		if !fromOK || !toOK || modes[mode] == "" {
			fail(w, r, http.StatusBadRequest, "Choose a start, a destination and a way to travel.")
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 12*time.Second)
		defer cancel()
		found, err := a.route(ctx, from, to, mode, lang(r), q.Get("avoid"))
		if err != nil {
			unavailable(w, r, err)
			return
		}
		reply(w, r, http.StatusOK, map[string]any{"routes": found})
	})

	addBasemap(mux, source)

	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		fail(w, r, http.StatusNotFound, "There is nothing at this address.")
	})
	return mux
}

func main() {
	var styles json.RawMessage
	if path := os.Getenv("STYLES_FILE"); path != "" {
		data, err := os.ReadFile(path)
		if err != nil || !json.Valid(data) {
			log.Fatalf("STYLES_FILE %s is not readable JSON: %v", path, err)
		}
		styles = data
	}
	source := newDetail()
	h := handler(apple{"https://maps.apple.com", http.DefaultClient}, source, styles)
	// The Android app runs this as a child process and talks to it over its input and output.
	if os.Getenv("EMBEDDED") != "" {
		// So that the first tile does not wait for Apple's key. If this fails, the tile tries.
		go func() {
			if err := source.Warm(); err != nil {
				log.Printf("getting a map key: %v", err)
			}
		}()
		// Buildings have a key of their own, which the first of them would otherwise wait for.
		go func() {
			if _, err := source.accessKey(); err != nil {
				log.Printf("getting a key for buildings: %v", err)
			}
		}()
		servePipe(h, os.Stdin, os.Stdout)
		return
	}
	port := os.Getenv("PORT")
	if port == "" {
		port = "8080"
	}
	server := &http.Server{
		Addr:              ":" + port,
		Handler:           h,
		ReadHeaderTimeout: 10 * time.Second,
	}
	log.Printf("Listening on %s", port)
	log.Fatal(server.ListenAndServe())
}
