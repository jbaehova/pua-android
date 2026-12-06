package store

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestDirsFollowXDG(t *testing.T) {
	tmp := t.TempDir()
	t.Setenv("XDG_CONFIG_HOME", filepath.Join(tmp, "cfg"))
	t.Setenv("XDG_CACHE_HOME", filepath.Join(tmp, "cache"))
	if got, want := ConfigDir(), filepath.Join(tmp, "cfg", "pua-android"); got != want {
		t.Errorf("ConfigDir() = %q, want %q", got, want)
	}
	if got, want := CacheDir(), filepath.Join(tmp, "cache", "pua-android"); got != want {
		t.Errorf("CacheDir() = %q, want %q", got, want)
	}
}

func TestDirsWithoutXDG(t *testing.T) {
	t.Setenv("XDG_CONFIG_HOME", "")
	t.Setenv("XDG_CACHE_HOME", "")
	for name, dir := range map[string]string{"ConfigDir": ConfigDir(), "CacheDir": CacheDir()} {
		if !filepath.IsAbs(dir) {
			t.Errorf("%s() = %q, want an absolute path", name, dir)
		}
	}
}

func TestKnownPhonesRoundTrip(t *testing.T) {
	t.Setenv("XDG_CONFIG_HOME", t.TempDir())

	if got := KnownPhones(); got == nil || len(got) != 0 {
		t.Fatalf("KnownPhones() with no file = %#v, want an empty list", got)
	}

	steps := []struct {
		name    string
		do      func() error
		wantIDs []string
	}{
		{"remember first", func() error { return Remember(KnownPhone{ID: "A1", Model: "SM-S931N", Address: "192.0.2.1:5555"}) }, []string{"A1"}},
		{"remember second", func() error { return Remember(KnownPhone{ID: "B2"}) }, []string{"A1", "B2"}},
		{"replace first", func() error { return Remember(KnownPhone{ID: "A1", Address: "192.0.2.9:40001"}) }, []string{"B2", "A1"}},
		{"forget unknown", func() error { return Forget("ZZ") }, []string{"B2", "A1"}},
		{"forget second", func() error { return Forget("B2") }, []string{"A1"}},
	}
	for _, s := range steps {
		if err := s.do(); err != nil {
			t.Fatalf("%s: %v", s.name, err)
		}
		got := KnownPhones()
		if len(got) != len(s.wantIDs) {
			t.Fatalf("%s: got %d phones, want %d", s.name, len(got), len(s.wantIDs))
		}
		for i, id := range s.wantIDs {
			if got[i].ID != id {
				t.Errorf("%s: phone %d is %q, want %q", s.name, i, got[i].ID, id)
			}
			if got[i].UpdatedAt == "" {
				t.Errorf("%s: phone %q has no updatedAt", s.name, id)
			}
		}
	}

	last := KnownPhones()[0]
	if last.Address != "192.0.2.9:40001" || last.Model != "" {
		t.Errorf("replaced phone = %+v, want the new address and no model", last)
	}
}

func TestPhonesFileShape(t *testing.T) {
	t.Setenv("XDG_CONFIG_HOME", t.TempDir())
	if err := Forget("nothing"); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(filepath.Join(ConfigDir(), "phones.json"))
	if err != nil {
		t.Fatal(err)
	}
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(data, &raw); err != nil {
		t.Fatal(err)
	}
	if string(raw["phones"]) != "[]" {
		t.Errorf(`"phones" = %s, want []`, raw["phones"])
	}
}

func TestKnownPhonesReadsTypeScriptFile(t *testing.T) {
	t.Setenv("XDG_CONFIG_HOME", t.TempDir())
	cases := []struct {
		name    string
		content string
		wantIDs []string
	}{
		{"file from the TypeScript host", `{
  "phones": [
    {
      "id": "R5EXAMPLE01X",
      "model": "SM-S931N",
      "address": "192.0.2.9:38073",
      "updatedAt": "2026-12-05T17:14:03.608Z"
    }
  ]
}`, []string{"R5EXAMPLE01X"}},
		{"broken file", `{"phones": [`, nil},
		{"no phones key", `{}`, nil},
	}
	for _, c := range cases {
		if err := os.MkdirAll(ConfigDir(), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(filepath.Join(ConfigDir(), "phones.json"), []byte(c.content), 0o600); err != nil {
			t.Fatal(err)
		}
		got := KnownPhones()
		if len(got) != len(c.wantIDs) {
			t.Errorf("%s: got %d phones, want %d", c.name, len(got), len(c.wantIDs))
			continue
		}
		for i, id := range c.wantIDs {
			if got[i].ID != id {
				t.Errorf("%s: phone %d is %q, want %q", c.name, i, got[i].ID, id)
			}
		}
	}
}
