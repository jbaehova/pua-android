# Contributing

Thanks for helping. pua-android drives real phones that people use every day, so changes are judged by what happens on a phone, not only by tests.

## Build and test

```sh
make build    # bin/pua-android
make test     # go vet and go test
make server   # rebuilds the phone-side server jar; needs a JDK and the Android SDK (build-tools 36.0.0, platform android-36)
make smoke    # checks the binary against a connected phone, without a model: about a minute
make site     # builds the website into site/dist
```

The host is Go (`cmd/`, `internal/`). The phone-side server is Java (`server/`); it runs under the shell user with `app_process` and is embedded in the binary as `internal/phone/pua-server.jar`. When you change `server/`, run `make server` and commit the new jar with your change.

The server's parts, in `server/src/dev/pua/server/`: `Rpc` (the methods), `Automation` (reading screens, refs, clicks), `Events` (when a screen has settled), `Input` (touches and keys), `TextEntry`, `Scroller`, `Guard` and `Policy` (the owner's limits), `Displays` (the agent display and its tasks), `Targets` (app names, settings pages, shortcuts) and `Clipboards`.

`make smoke` runs `bench/smoke.sh`: scripted steps through the CLI with an expected result each (taps, text, a slider, a drag, web pages, the owner's limits on a payment button and a password field, leaving nothing behind). It is written for a Galaxy with an English interface; other phones will need other expectations. Run it after changing the server or the text that screens are shown as.

`bin/pua-android rpc <method> '<json params>'` calls the phone-side server directly, which helps when debugging.

The website is built from `docs/` and `site/` by a small Go program in `site/`, a module of its own so the binary gains no dependency. A page in `docs/` is plain Markdown that also reads well on GitHub; a new one has to be added to the page order in `site/main.go`.

## Rules that come from real incidents

- The phone-side server must exit when its work is done, and must release its display first. A leftover process once froze a phone's interface for two minutes.
- Do not trust an action's return value. Check that the screen changed: some views accept a scroll or a text change and do nothing.
- Lists recycle their rows, so the same ref can show another row after a scroll. Compare content, not refs, across scrolls.
- Never weaken the owner limits (`internal/policy`, `server/.../Policy.java`) to make a test pass.
- Use made-up identifiers in tests and docs: no real serial numbers, addresses, names or app data.

## Testing on a phone

- Start with system apps such as Clock, Calculator and Settings.
- Do not run tasks that spend money or message other people.
- After benchmark runs that create things, run `bench/cleanup.sh`.
- Say in your pull request which phone, Android version and vendor skin you tried it on.

## Reporting how it works on your phone

Phones differ a lot between vendors. A device report (see the issue templates) is one of the most useful contributions, also when everything works.

## Style

- Project text is in English: code, comments, docs and commit messages.
- Commit messages follow Conventional Commits (`feat:`, `fix:`, `docs:`, `chore:`, `test:`).
- Run `gofmt`. Comments say why, not what.
