package main

import (
	"bufio"
	"bytes"
	"context"
	"encoding/base64"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
)

// servePipe answers requests from the app that started this process, without listening on any
// port, so that nothing else on the phone can use the server. Each line read is "id target",
// e.g. "7 /v1/styles", and is answered by a line "id status body". Answers come in whatever
// order they are ready. A body that is not JSON, such as a tile, is sent as base64. It returns
// once the input closes. The line "cancel id" gives up on a request, which then gets no answer.
func servePipe(h http.Handler, in io.Reader, out io.Writer) {
	var writing sync.Mutex
	var answering sync.WaitGroup
	// What to call to give up on each request still being answered.
	var cancels sync.Map
	lines := bufio.NewScanner(in)
	for lines.Scan() {
		id, target, _ := strings.Cut(lines.Text(), " ")
		if id == "cancel" {
			if cancel, ok := cancels.Load(target); ok {
				cancel.(context.CancelFunc)()
			}
			continue
		}
		ctx, cancel := context.WithCancel(context.Background())
		cancels.Store(id, cancel)
		answering.Go(func() {
			defer cancels.Delete(id)
			defer cancel()
			w := httptest.NewRecorder()
			if r, err := http.NewRequestWithContext(ctx, http.MethodGet, "https://darwin.internal"+target, nil); err == nil {
				h.ServeHTTP(w, r)
			} else {
				w.WriteHeader(http.StatusBadRequest)
			}
			// Nobody is waiting for the answer to a cancelled request.
			if ctx.Err() != nil {
				return
			}
			body := bytes.TrimSpace(w.Body.Bytes())
			if kind := w.Header().Get("Content-Type"); kind != "" && !strings.HasPrefix(kind, "application/json") {
				body = base64.StdEncoding.AppendEncode(nil, w.Body.Bytes())
			}
			writing.Lock()
			defer writing.Unlock()
			// Neither the JSON encoder nor base64 puts a line break inside an answer.
			fmt.Fprintf(out, "%s %d %s\n", id, w.Code, body)
		})
	}
	answering.Wait()
}
