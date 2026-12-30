package config

import "strings"

// NaturalLess orders paths as clients order a folder's files: numbers by value, letters whatever their case.
func NaturalLess(a, b string) bool {
	x, y := strings.ToLower(a), strings.ToLower(b)
	for x != "" && y != "" {
		nx, ny := leadingDigits(x), leadingDigits(y)
		if nx > 0 && ny > 0 {
			dx, dy := strings.TrimLeft(x[:nx], "0"), strings.TrimLeft(y[:ny], "0")
			if len(dx) != len(dy) {
				return len(dx) < len(dy)
			}
			if dx != dy {
				return dx < dy
			}
			x, y = x[nx:], y[ny:]
			continue
		}
		if x[0] != y[0] {
			// A folder's files before the next folder's
			if x[0] == '/' || y[0] == '/' {
				return x[0] == '/'
			}
			return x[0] < y[0]
		}
		x, y = x[1:], y[1:]
	}
	return len(x) < len(y)
}

func leadingDigits(s string) int {
	n := 0
	for n < len(s) && s[n] >= '0' && s[n] <= '9' {
		n++
	}
	return n
}
