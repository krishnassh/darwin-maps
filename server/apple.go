package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
)

const userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
	"Chrome/140.0.0.0 Safari/537.36"

// apple calls the endpoints that the maps.apple.com web page uses. They are private to Apple,
// and the request bodies here are cut down from what the page sends.
type apple struct {
	base   string
	client *http.Client
}

func (a apple) post(ctx context.Context, path, lang string, body, into any) error {
	data, err := json.Marshal(body)
	if err != nil {
		return err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, a.base+path, bytes.NewReader(data))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept-Language", lang)
	// The endpoints expect to be called by the web page, so send what a browser on it would.
	req.Header.Set("User-Agent", userAgent)
	req.Header.Set("Origin", "https://maps.apple.com")
	req.Header.Set("Referer", "https://maps.apple.com/")
	res, err := a.client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		reason, _ := io.ReadAll(io.LimitReader(res.Body, 500))
		return fmt.Errorf("%s answered %s: %s", path, res.Status, reason)
	}
	answer, err := io.ReadAll(res.Body)
	if err != nil {
		return err
	}
	if err := json.Unmarshal(answer, into); err != nil {
		return fmt.Errorf("%s sent %s instead of data (%w): %.300s",
			path, res.Header.Get("Content-Type"), err, strings.Join(strings.Fields(string(answer)), " "))
	}
	return nil
}
