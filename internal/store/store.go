// Package store keeps pua-android's files on the computer: the config directory, the cache directory and the
// list of phones set up for Wi-Fi.
package store

import (
	"encoding/json"
	"os"
	"path/filepath"
	"runtime"
	"time"
)

const appName = "pua-android"

// KnownPhone is a phone that was set up for Wi-Fi, so the host can reconnect to it by itself.
type KnownPhone struct {
	// ID is the phone's own serial (ro.serialno), the same over USB and Wi-Fi.
	ID    string `json:"id"`
	Model string `json:"model,omitempty"`
	// Address is the last address that answered adb connect, as ip:port.
	Address   string `json:"address,omitempty"`
	UpdatedAt string `json:"updatedAt"`
}

// phonesFile is the shape of phones.json. It is the same as the TypeScript host wrote, so an existing file
// keeps working.
type phonesFile struct {
	Phones []KnownPhone `json:"phones"`
}

func home() string {
	if h, err := os.UserHomeDir(); err == nil {
		return h
	}
	return "."
}

// ConfigDir is $XDG_CONFIG_HOME/pua-android, else ~/.config/pua-android on macOS and Linux and
// %AppData%\pua-android on Windows.
func ConfigDir() string {
	if x := os.Getenv("XDG_CONFIG_HOME"); x != "" {
		return filepath.Join(x, appName)
	}
	if runtime.GOOS == "windows" {
		if a := os.Getenv("AppData"); a != "" {
			return filepath.Join(a, appName)
		}
		return filepath.Join(home(), "AppData", "Roaming", appName)
	}
	return filepath.Join(home(), ".config", appName)
}

// CacheDir is $XDG_CACHE_HOME/pua-android, else ~/.cache/pua-android on macOS and Linux and
// %LocalAppData%\pua-android\cache on Windows. Created on demand by callers.
func CacheDir() string {
	if x := os.Getenv("XDG_CACHE_HOME"); x != "" {
		return filepath.Join(x, appName)
	}
	if runtime.GOOS == "windows" {
		if a := os.Getenv("LocalAppData"); a != "" {
			return filepath.Join(a, appName, "cache")
		}
		return filepath.Join(home(), "AppData", "Local", appName, "cache")
	}
	return filepath.Join(home(), ".cache", appName)
}

func phonesPath() string {
	return filepath.Join(ConfigDir(), "phones.json")
}

// KnownPhones reads phones.json from ConfigDir. A missing or broken file gives an empty list.
func KnownPhones() []KnownPhone {
	data, err := os.ReadFile(phonesPath())
	if err != nil {
		return []KnownPhone{}
	}
	var f phonesFile
	if err := json.Unmarshal(data, &f); err != nil || f.Phones == nil {
		return []KnownPhone{}
	}
	return f.Phones
}

func writePhones(phones []KnownPhone) error {
	if phones == nil {
		phones = []KnownPhone{}
	}
	data, err := json.MarshalIndent(phonesFile{Phones: phones}, "", "  ")
	if err != nil {
		return err
	}
	path := phonesPath()
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	return os.WriteFile(path, data, 0o600)
}

func without(phones []KnownPhone, id string) []KnownPhone {
	out := make([]KnownPhone, 0, len(phones))
	for _, p := range phones {
		if p.ID != id {
			out = append(out, p)
		}
	}
	return out
}

// Remember adds or replaces a phone by ID and stamps UpdatedAt.
func Remember(p KnownPhone) error {
	p.UpdatedAt = time.Now().UTC().Format("2006-01-02T15:04:05.000Z")
	return writePhones(append(without(KnownPhones(), p.ID), p))
}

// Forget removes a phone by ID.
func Forget(id string) error {
	return writePhones(without(KnownPhones(), id))
}
