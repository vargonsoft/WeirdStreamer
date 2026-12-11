package media

import (
	"bytes"
	"context"
	"fmt"
	"strings"
)

// AcoustIDFingerprint is an audio file's Chromaprint fingerprint as AcoustID takes it (compressed, base64), from
// its first 120 seconds, made by ffmpeg's chromaprint muxer at low priority (docs/MUSIC.md, Matching).
func AcoustIDFingerprint(ctx context.Context, path string) (string, error) {
	var out, errOut bytes.Buffer
	cmd := backgroundCommand(ctx, "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-i", path,
		"-t", "120", "-map", "0:a:0", "-f", "chromaprint", "-fp_format", "base64", "-")
	cmd.Stdout, cmd.Stderr = &out, &errOut
	if err := cmd.Run(); err != nil {
		if msg := strings.TrimSpace(errOut.String()); msg != "" {
			return "", fmt.Errorf("%v: %s", err, lastLine(msg))
		}
		return "", err
	}
	fp := strings.TrimSpace(out.String())
	if fp == "" {
		return "", fmt.Errorf("ffmpeg made no fingerprint")
	}
	return fp, nil
}

// BusyFor says whether a background job reading path should wait, and why (busyFor).
func BusyFor(path string, streams *StreamTracker) (bool, string) { return busyFor(path, streams) }
