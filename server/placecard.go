package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"strconv"
	"strings"
)

// placeCard is what the card about a place shows, from Apple's own page for it.
type placeCard struct {
	Name     string   `json:"name"`
	Category string   `json:"category,omitempty"`
	Location []string `json:"location,omitempty"`
	Lat      float64  `json:"lat"`
	Lon      float64  `json:"lon"`
	Phone    string   `json:"phone,omitempty"`
	Website  string   `json:"website,omitempty"`
	Facts    []fact   `json:"facts"`
	Rating   *rating  `json:"rating,omitempty"`
	About    *about   `json:"about,omitempty"`
	Photos   []photo  `json:"photos"`
	Guides   []guide  `json:"guides"`
}

// fact is a number about a place, such as its population. Unit is Apple's name for it.
type fact struct {
	Title string  `json:"title"`
	Value float64 `json:"value"`
	Unit  string  `json:"unit"`
}

type rating struct {
	Percent int `json:"percent"`
	Count   int `json:"count"`
}

type about struct {
	Text string `json:"text"`
	URL  string `json:"url"`
}

type photo struct {
	Title  string `json:"title,omitempty"`
	URL    string `json:"url"`
	Credit string `json:"credit,omitempty"`
}

type guide struct {
	Title     string `json:"title"`
	Publisher string `json:"publisher,omitempty"`
	Image     string `json:"image"`
	URL       string `json:"url"`
}

type localized []struct {
	StringValue string `json:"stringValue"`
}

func (l localized) first() string {
	if len(l) == 0 {
		return ""
	}
	return l[0].StringValue
}

type photoChoice struct {
	Photo struct {
		Versions []struct {
			URL  string `json:"url"`
			Type string `json:"urlType"`
		} `json:"photoVersion"`
	} `json:"photo"`
	Attribution struct {
		Name string `json:"displayName"`
	} `json:"attribution"`
}

// sized is the picture at about the size asked for, where Apple offers to make one.
func (p photoChoice) sized(width, height int) string {
	url := ""
	for _, v := range p.Photo.Versions {
		if v.Type == "URL_TYPE_AMP_TEMPLATE" {
			return strings.NewReplacer("{w}", strconv.Itoa(width), "{h}", strconv.Itoa(height),
				"{c}", "bb", "{f}", "jpg").Replace(v.URL)
		}
		if url == "" {
			url = v.URL
		}
	}
	return url
}

type pageValue struct {
	Entity *struct {
		Name      localized `json:"name"`
		Telephone string    `json:"telephone"`
		URL       string    `json:"url"`
	} `json:"entity"`
	AddressObject *struct {
		Lines    []string `json:"formattedAddressLines"`
		Location string   `json:"locationAddress"`
	} `json:"addressObject"`
	PlaceInfo *struct {
		Center latLng `json:"center"`
	} `json:"placeInfo"`
	Factoid *struct {
		Title  string  `json:"title"`
		Number float64 `json:"number"`
		Unit   string  `json:"unit"`
	} `json:"factoid"`
	Rating *struct {
		Score float64 `json:"score"`
		Max   float64 `json:"maxScore"`
		Count int     `json:"numRatingsUsedForScore"`
	} `json:"rating"`
	Containment *struct {
		Line struct {
			Format []string `json:"formatString"`
		} `json:"containmentLine"`
	} `json:"containmentPlace"`
	Text *struct {
		Title string `json:"title"`
		Text  string `json:"text"`
		URL   string `json:"attributionUrl"`
	} `json:"textBlock"`
	Photos *struct {
		Name   localized     `json:"categoryName"`
		Photos []photoChoice `json:"photo"`
	} `json:"categorizedPhotos"`
	Collection *struct {
		Title localized     `json:"displayTitle"`
		Photo []photoChoice `json:"photo"`
		ID    struct {
			Sharded struct {
				Muid     string `json:"muid"`
				Provider int    `json:"resultProviderId"`
			} `json:"shardedId"`
		} `json:"collectionId"`
		Publisher struct {
			Name string `json:"name"`
		} `json:"publisher"`
	} `json:"placeCollection"`
}

var (
	errNoPlace = errors.New("there is no page for this place")
	pageData   = regexp.MustCompile(`(?s)<script id="shell-props" type="application/json">(.*?)</script>`)
	// The containment line marks the part to link, as "{s:s}Florida, US{/s:s}".
	lineMarks = regexp.MustCompile(`\{/?[a-z]:[a-z]\}`)
	placeID   = regexp.MustCompile(`^[0-9]{1,20}$`)
)

// placeCard reads the page about a place, which Apple serves to anyone with the facts written into
// it. Unlike the page's search, it needs no check for bots.
func (a apple) placeCard(ctx context.Context, id, lang string) (placeCard, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet,
		a.base+"/place?auid="+id+"&lsp=9902", nil)
	if err != nil {
		return placeCard{}, err
	}
	req.Header.Set("Accept-Language", lang)
	req.Header.Set("User-Agent", userAgent)
	res, err := a.client.Do(req)
	if err != nil {
		return placeCard{}, err
	}
	defer res.Body.Close()
	if res.StatusCode == http.StatusNotFound {
		return placeCard{}, errNoPlace
	}
	if res.StatusCode != http.StatusOK {
		return placeCard{}, fmt.Errorf("the place page answered %s", res.Status)
	}
	page, err := io.ReadAll(io.LimitReader(res.Body, 4<<20))
	if err != nil {
		return placeCard{}, err
	}
	return readPlacePage(page, id)
}

func readPlacePage(page []byte, id string) (placeCard, error) {
	found := pageData.FindSubmatch(page)
	if found == nil {
		return placeCard{}, errors.New("the place page has no data in it")
	}
	var props struct {
		State struct {
			Places map[string]struct {
				Components []struct {
					Values []json.RawMessage `json:"value"`
				} `json:"component"`
			} `json:"placeCache"`
		} `json:"initialState"`
	}
	if err := json.Unmarshal(found[1], &props); err != nil {
		return placeCard{}, fmt.Errorf("reading the place page: %w", err)
	}
	cached, ok := props.State.Places[id]
	if !ok {
		return placeCard{}, errNoPlace
	}
	d := placeCard{Facts: []fact{}, Photos: []photo{}, Guides: []guide{}}
	for _, component := range cached.Components {
		for _, raw := range component.Values {
			var v pageValue
			// A part in a shape not expected is left off the card, not the whole card.
			if json.Unmarshal(raw, &v) != nil {
				continue
			}
			d.add(v)
		}
	}
	if d.Name == "" {
		return placeCard{}, errNoPlace
	}
	return d, nil
}

func (d *placeCard) add(v pageValue) {
	switch {
	case v.Entity != nil:
		d.Name, d.Phone, d.Website = v.Entity.Name.first(), v.Entity.Telephone, v.Entity.URL
	case v.AddressObject != nil:
		if v.AddressObject.Location != "" {
			d.Location = strings.Split(v.AddressObject.Location, "\n")
		} else {
			d.Location = v.AddressObject.Lines
		}
	case v.PlaceInfo != nil:
		d.Lat, d.Lon = v.PlaceInfo.Center.Lat, v.PlaceInfo.Center.Lng
	case v.Factoid != nil:
		d.Facts = append(d.Facts, fact{v.Factoid.Title, v.Factoid.Number,
			strings.ToLower(strings.TrimPrefix(v.Factoid.Unit, "UNIT_TYPE_"))})
	case v.Rating != nil && v.Rating.Max > 0 && v.Rating.Count > 0:
		d.Rating = &rating{int(v.Rating.Score*100/v.Rating.Max + 0.5), v.Rating.Count}
	case v.Containment != nil && len(v.Containment.Line.Format) > 0:
		d.Category = lineMarks.ReplaceAllString(v.Containment.Line.Format[0], "")
	case v.Text != nil && v.Text.Title == "Wikipedia":
		d.About = &about{v.Text.Text, v.Text.URL}
	case v.Photos != nil && len(v.Photos.Photos) > 0 && len(d.Photos) < 3:
		first := v.Photos.Photos[0]
		if url := first.sized(600, 600); url != "" {
			d.Photos = append(d.Photos, photo{v.Photos.Name.first(), url, first.Attribution.Name})
		}
	case v.Collection != nil && len(v.Collection.Photo) > 0 && len(d.Guides) < 12:
		c := v.Collection
		id := c.ID.Sharded
		image := c.Photo[0].sized(600, 400)
		if title := c.Title.first(); title != "" && image != "" && placeID.MatchString(id.Muid) {
			d.Guides = append(d.Guides, guide{title, c.Publisher.Name, image, fmt.Sprintf(
				"https://maps.apple.com/guides?curated=%s&_provider=%d", id.Muid, id.Provider)})
		}
	}
}
