package version

import (
	"regexp"
	"strings"
	"testing"
)

func TestValueIsNormalizedSemver(t *testing.T) {
	if strings.TrimSpace(Value) != Value {
		t.Fatalf("version contains whitespace: %q", Value)
	}
	if !regexp.MustCompile(`^\d+\.\d+\.\d+([.-][0-9A-Za-z.-]+)?$`).MatchString(Value) {
		t.Fatalf("invalid repository version %q", Value)
	}
}
