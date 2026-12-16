package main

import (
	"bytes"
	"strings"
	"testing"
)

func TestPipe(t *testing.T) {
	var out bytes.Buffer
	h := handler(apple{}, nil, []byte("[\n  {\"id\": \"default\"}\n]"))
	servePipe(h, strings.NewReader("1 /v1/styles\n2 /nope\n3 %zz\n"), &out)

	answers := out.String()
	if strings.Count(answers, "\n") != 3 {
		t.Fatalf("want one line for each request, got %q", answers)
	}
	for _, want := range []string{`1 200 {"styles":[{"id":"default"}]}`, `2 404 {"error":`, "3 400 "} {
		if !strings.Contains(answers, want) {
			t.Errorf("missing %q in %q", want, answers)
		}
	}
}
