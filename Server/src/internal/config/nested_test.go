package config

import "testing"

// A library inside another's folder holds its own files: the outer library's walks leave its folder
// out, and its files belong to it alone.
func TestNestedLibrary(t *testing.T) {
	old := GlobalConfig
	defer func() { GlobalConfig = old }()
	GlobalConfig = &Config{}
	outer := MediaPath{ID: "aaaa", Name: "Home", Folders: []string{"/media/home"}}
	inner := MediaPath{ID: "bbbb", Name: "Trips", Folders: []string{"/media/home/Family/Trips"}, GuideFiller: true}
	GlobalConfig.Media.Paths = []MediaPath{outer, inner}

	if l, ok := OtherLibrary("/media/home/Family/Trips", outer); !ok || l.ID != "bbbb" {
		t.Fatalf("the inner library's folder isn't another library: %v %v", l, ok)
	}
	if _, ok := OtherLibrary("/media/home/Family/Trips", inner); ok {
		t.Fatal("a library's own folder counted as another")
	}
	if _, ok := OtherLibrary("/media/home/Family", outer); ok {
		t.Fatal("a plain folder counted as a library")
	}
	file := "/media/home/Family/Trips/2019/beach.mp4"
	if InLibrary(file, outer) || !InLibrary(file, inner) {
		t.Fatal("the inner library's file isn't its alone")
	}
	if !InLibrary("/media/home/Family/party.mp4", outer) {
		t.Fatal("the outer library lost its own file")
	}
	if c, _ := ClientPath(file); c != "bbbb/2019/beach.mp4" {
		t.Fatalf("client path %q", c)
	}
	if _, _, ok := DiskPath("aaaa/Family/Trips/2019/beach.mp4"); ok {
		t.Fatal("the inner library's file reached through the outer one")
	}
	if !InGuideFiller(file) || InGuideFiller("/media/home/Family/party.mp4") {
		t.Fatal("filler isn't the innermost library's setting")
	}
}
