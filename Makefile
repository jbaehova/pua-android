# Development tasks. Release binaries are built by .github/workflows/release.yml.
VERSION ?= $(shell git describe --tags --always --dirty 2>/dev/null || echo dev)
LDFLAGS := -s -w -X main.version=$(VERSION)

.PHONY: build test smoke server site fmt

# Builds bin/pua-android (bin/pua-android.exe on Windows).
build:
	go build -trimpath -ldflags "$(LDFLAGS)" -o bin/ ./cmd/pua-android

# The last line tests the phone-side server's parts that need no phone, and wants a JDK.
test:
	go vet ./...
	go test ./...
	@if command -v javac >/dev/null; then server/test.sh; else echo "no JDK: server/test.sh skipped"; fi

# Checks the built binary against a connected phone, without a model: about a minute.
smoke: build
	bench/smoke.sh

# Rebuilds the phone-side server jar that the host embeds. Needs a JDK and the Android SDK
# (build-tools 36.0.0 and platform android-36). Run "make build" afterwards.
server:
	server/build.sh

# Builds the website into site/dist from docs/ and site/. Open site/dist/index.html to look at it.
site:
	cd site && go run . -out dist -version $(shell git describe --tags --abbrev=0 2>/dev/null)

fmt:
	gofmt -w cmd internal site
