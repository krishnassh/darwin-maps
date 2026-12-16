package main

import (
	"bytes"
	"context"
	"encoding/base64"
	"errors"
	"strings"
	"testing"
)

type tiles struct{}

func (tiles) Tile(_ context.Context, _, _ string, z, _, _ int) ([]byte, error) {
	if z == 0 {
		return nil, errors.New("down")
	}
	return []byte("tile\n\x00"), nil
}

func (tiles) Image(_ context.Context, _, name string) ([]byte, error) { return []byte(name), nil }

func (tiles) Raster(_ context.Context, kind string, _, _, _ int) ([]byte, error) {
	return []byte("\xff\xd8\xff" + kind), nil
}

func TestBasemapOverPipe(t *testing.T) {
	var out bytes.Buffer
	h := handler(apple{}, tiles{}, nil)
	servePipe(h, strings.NewReader("1 /v1/styles\n2 /v1/style/dark.json\n"+
		"3 /v1/tiles/2/dark/road/3/1/2.pbf\n4 /v1/tiles/2/dark/road/0/0/0.pbf\n"+
		"5 /v1/images/dark/shield/1/3/4/N-5\n6 /v1/raster/2/imagery/3/1/2\n"), &out)

	answers := out.String()
	if strings.Count(answers, "\n") != 6 {
		t.Fatalf("want one line for each request, got %q", answers)
	}
	for _, want := range []string{
		`"dark":"https://darwin.internal/v1/style/dark.json"`,
		`https://darwin.internal/v1/tiles/2/dark/road/{z}/{x}/{y}.pbf`,
		"3 200 " + base64.StdEncoding.EncodeToString([]byte("tile\n\x00")) + "\n",
		`4 502 {"error":`,
		"6 200 " + base64.StdEncoding.EncodeToString([]byte("\xff\xd8\xffimagery")) + "\n",
		"5 200 " + base64.StdEncoding.EncodeToString([]byte("shield/1/3/4/N-5")) + "\n",
	} {
		if !strings.Contains(answers, want) {
			t.Errorf("missing %q in %q", want, answers)
		}
	}
}

// cancellable is a tile source that does not answer until the request is cancelled.
type cancellable struct{ tiles }

func (cancellable) Tile(ctx context.Context, _, _ string, _, _, _ int) ([]byte, error) {
	<-ctx.Done()
	return nil, ctx.Err()
}

func TestPipeCancel(t *testing.T) {
	var out bytes.Buffer
	h := handler(apple{}, cancellable{}, nil)
	// It would never return if the cancel were lost.
	servePipe(h, strings.NewReader("1 /v1/tiles/2/dark/road/3/1/2.pbf\ncancel 1\n"), &out)
	if out.Len() != 0 {
		t.Errorf("a cancelled request was answered: %q", out.String())
	}
}
