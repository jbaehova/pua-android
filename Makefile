# Development tasks. Release binaries are built by .github/workflows/release.yml.
VERSION ?= $(shell git describe --tags --always --dirty 2>/dev/null || echo dev)
LDFLAGS := -s -w -X main.version=$(VERSION)

.PHONY: build test smoke server fmt

# Builds bin/pua-android (bin/pua-android.exe on Windows).
build:
	go build -trimpath -ldflags "$(LDFLAGS)" -o bin/ ./cmd/pua-android

test:
	go vet ./...
	go test ./...

# Checks the built binary against a connected phone, without a model: about a minute.
smoke: build
	bench/smoke.sh

# Rebuilds the phone-side server jar that the host embeds. Needs a JDK and the Android SDK
# (build-tools 36.0.0 and platform android-36). Run "make build" afterwards.
server:
	server/build.sh

fmt:
	gofmt -w cmd internal
