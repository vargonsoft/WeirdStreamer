package media

import "github.com/weirdstreamer/server/internal/shares"

// ErrNotAnswering, Answers and NotAnswering: see the shares package (a share that has stopped answering).
var ErrNotAnswering = shares.ErrNotAnswering

func Answers(path string) bool           { return shares.Answers(path) }
func NotAnswering(op, path string) error { return shares.NotAnswering(op, path) }
