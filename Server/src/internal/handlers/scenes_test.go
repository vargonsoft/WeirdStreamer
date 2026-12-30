package handlers

import (
	"slices"
	"testing"
)

func TestSceneStarts(t *testing.T) {
	if got := sceneStarts([]int{10, 20, 70, 140, 150, 400}); !slices.Equal(got, []int{10, 140, 400}) {
		t.Errorf("starts %v", got)
	}
	if got := sceneStarts(nil); len(got) != 0 {
		t.Errorf("starts %v of nothing", got)
	}
}
