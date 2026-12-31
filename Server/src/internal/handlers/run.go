package handlers

import (
	"crypto/rand"
	"net/http"
)

// runID names this run of the server. A restart loses the transcodes, and a browser says so only once what it has loaded
// runs out: the web player sees it by this instead, and goes on with a new stream before then.
var runID = rand.Text()

func sayRun(w http.ResponseWriter) { w.Header().Set("X-Server-Run", runID) }
