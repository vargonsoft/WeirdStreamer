package media

import (
	"bytes"
	"context"
	"fmt"
	"strings"

	"github.com/weirdstreamer/server/internal/cdimage"
)

// AcoustIDFingerprint is an audio file's Chromaprint fingerprint as AcoustID takes it (compressed, base64), from
// its first 120 seconds, made by ffmpeg's chromaprint muxer at low priority (docs/MUSIC.md, Matching).
func AcoustIDFingerprint(ctx context.Context, path string) (string, error) {
	var out, errOut bytes.Buffer
	input := []string{"-i", path}
	if _, _, ok := cdimage.SplitTrack(path); ok { // a CD image's track: its bytes of the .bin
		var err error
		if input, err = cdTrackInput(path, 0); err != nil {
			return "", err
		}
	}
	args := append([]string{"-nostdin", "-hide_banner", "-loglevel", "error"}, input...)
	args = append(args, "-t", "120", "-map", "0:a:0", "-f", "chromaprint", "-fp_format", "base64", "-")
	cmd := backgroundCommand(ctx, "ffmpeg", args...)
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
// A CD image's track is read from its sheet's disk.
func BusyFor(path string, streams *StreamTracker) (bool, string) {
	if sheet, _, ok := cdimage.SplitTrack(path); ok {
		path = sheet
	}
	return busyFor(path, streams)
}
