package policy

import (
	"encoding/json"
	"os"
	"path/filepath"
	"slices"
	"testing"
)

func writeConfig(t *testing.T, content string) {
	t.Helper()
	path := filepath.Join(t.TempDir(), "config.json")
	if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
	t.Setenv("PUA_ANDROID_CONFIG", path)
}

func TestConfigPath(t *testing.T) {
	t.Setenv("PUA_ANDROID_CONFIG", "")
	t.Setenv("XDG_CONFIG_HOME", filepath.Join("x", "cfg"))
	if got, want := ConfigPath(), filepath.Join("x", "cfg", "pua-android", "config.json"); got != want {
		t.Errorf("ConfigPath() = %q, want %q", got, want)
	}
	t.Setenv("PUA_ANDROID_CONFIG", filepath.Join("y", "mine.json"))
	if got, want := ConfigPath(), filepath.Join("y", "mine.json"); got != want {
		t.Errorf("ConfigPath() with override = %q, want %q", got, want)
	}
}

func TestLoad(t *testing.T) {
	cases := []struct {
		name        string
		config      string // empty means no file
		blocked     []string
		notBlocked  []string
		blockedLen  int
		allowSendIn []string
		allowRisky  bool
	}{
		{
			name:        "no file gives the defaults",
			blocked:     []string{"viva.republica.toss", "com.kbstar.kbbank", "com.onepassword.android"},
			blockedLen:  len(defaultBlocked),
			allowSendIn: []string{},
		},
		{
			name:        "broken file gives the defaults",
			config:      `{"allowSendIn": [`,
			blocked:     []string{"viva.republica.toss"},
			blockedLen:  len(defaultBlocked),
			allowSendIn: []string{},
		},
		{
			name:        "the owner's existing config",
			config:      `{ "allowSendIn": ["Alex Kim"] }`,
			blocked:     []string{"viva.republica.toss"},
			blockedLen:  len(defaultBlocked),
			allowSendIn: []string{"Alex Kim"},
		},
		{
			name:        "allowApps removes a default and blockApps adds one",
			config:      `{"allowApps": ["viva.republica.toss"], "blockApps": ["com.example.diary", "com.kbstar.kbbank"], "allowRisky": true}`,
			blocked:     []string{"com.example.diary", "com.kbstar.kbbank"},
			notBlocked:  []string{"viva.republica.toss"},
			blockedLen:  len(defaultBlocked), // one removed, one added, one duplicate ignored
			allowSendIn: []string{},
			allowRisky:  true,
		},
		{
			name:        "allowApps wins over blockApps",
			config:      `{"allowApps": ["com.example.diary"], "blockApps": ["com.example.diary"]}`,
			notBlocked:  []string{"com.example.diary"},
			blockedLen:  len(defaultBlocked),
			allowSendIn: []string{},
		},
		{
			name:        "allowRisky must be true to count",
			config:      `{"allowRisky": false}`,
			blockedLen:  len(defaultBlocked),
			allowSendIn: []string{},
		},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			if c.config == "" {
				t.Setenv("PUA_ANDROID_CONFIG", filepath.Join(t.TempDir(), "missing.json"))
			} else {
				writeConfig(t, c.config)
			}
			p := Load()
			for _, pkg := range c.blocked {
				if !slices.Contains(p.BlockedPackages, pkg) {
					t.Errorf("%s should be blocked", pkg)
				}
			}
			for _, pkg := range c.notBlocked {
				if slices.Contains(p.BlockedPackages, pkg) {
					t.Errorf("%s should not be blocked", pkg)
				}
			}
			if len(p.BlockedPackages) != c.blockedLen {
				t.Errorf("%d packages blocked, want %d", len(p.BlockedPackages), c.blockedLen)
			}
			if !slices.Equal(p.AllowSendIn, c.allowSendIn) || p.AllowSendIn == nil {
				t.Errorf("AllowSendIn = %#v, want %#v", p.AllowSendIn, c.allowSendIn)
			}
			if p.AllowRisky != c.allowRisky {
				t.Errorf("AllowRisky = %v, want %v", p.AllowRisky, c.allowRisky)
			}
			if !slices.Equal(p.MessagingPackages, messaging) {
				t.Errorf("MessagingPackages = %v, want the built-in list", p.MessagingPackages)
			}
		})
	}
}

func TestPolicyJSONKeys(t *testing.T) {
	t.Setenv("PUA_ANDROID_CONFIG", filepath.Join(t.TempDir(), "missing.json"))
	data, err := json.Marshal(Load())
	if err != nil {
		t.Fatal(err)
	}
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(data, &raw); err != nil {
		t.Fatal(err)
	}
	for _, key := range []string{"blockedPackages", "messagingPackages", "allowSendIn", "allowRisky"} {
		if _, ok := raw[key]; !ok {
			t.Errorf("policy JSON has no %q key, which the phone-side server reads", key)
		}
	}
	if string(raw["allowSendIn"]) != "[]" {
		t.Errorf(`"allowSendIn" = %s, want [] and not null`, raw["allowSendIn"])
	}
}

func TestLoadDoesNotShareDefaults(t *testing.T) {
	t.Setenv("PUA_ANDROID_CONFIG", filepath.Join(t.TempDir(), "missing.json"))
	p := Load()
	p.MessagingPackages[0] = "changed"
	p.BlockedPackages[0] = "changed"
	if q := Load(); q.MessagingPackages[0] == "changed" || q.BlockedPackages[0] == "changed" {
		t.Error("changing a loaded policy changed the built-in lists")
	}
}

func TestMessagingAppsAddsToTheBuiltInList(t *testing.T) {
	writeConfig(t, `{"messagingApps": ["com.example.chat", "com.kakao.talk", ""]}`)
	p := Load()
	if !slices.Contains(p.MessagingPackages, "com.example.chat") {
		t.Errorf("com.example.chat is not checked as a messaging app: %v", p.MessagingPackages)
	}
	if len(p.MessagingPackages) != len(messaging)+1 {
		t.Errorf("%d messaging apps, want the built-in %d and one more", len(p.MessagingPackages), len(messaging))
	}
}
