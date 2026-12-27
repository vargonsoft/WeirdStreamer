package handlers

import (
	"crypto/rand"
	"net/http"
	"strconv"
	"sync"
)

// speedTestSize is the most a player reads to measure its connection; it stops after a few seconds.
const speedTestSize = 16 << 20

// speedTestBlock is random, so nothing on the way can compress it.
var speedTestBlock = sync.OnceValue(func() []byte {
	b := make([]byte, 1<<20)
	rand.Read(b)
	return b
})

// SpeedTest sends bytes that mean nothing, for a player that plays a smaller stream than the file to see
// whether its connection has become faster (the apps' Bandwidth, the web's bandwidth.js).
func SpeedTest(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Length", strconv.Itoa(speedTestSize))
	w.Header().Set("Cache-Control", "no-store")
	block := speedTestBlock()
	for sent := 0; sent < speedTestSize; sent += len(block) {
		if _, err := w.Write(block); err != nil {
			return // it has seen enough
		}
	}
}
