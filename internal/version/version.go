package version

import (
	_ "embed"
	"strings"
)

//go:embed VERSION
var raw string

var Value = strings.TrimSpace(raw)
