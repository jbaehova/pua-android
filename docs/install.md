# Install

pua-android is one binary on your computer. There is nothing to install on the phone. The only other thing it needs is `adb`.

## The binary

**macOS and Linux**

```sh
curl -fsSL https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.sh | sh
```

**Windows** (PowerShell)

```powershell
irm https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.ps1 | iex
```

The scripts download the binary for your machine from the latest GitHub release, verify its SHA-256 checksum, and put it in `~/.local/bin` (macOS, Linux) or `%LOCALAPPDATA%\Programs\pua-android` (Windows, added to your PATH).

| Variable | What it does |
| --- | --- |
| `PUA_ANDROID_VERSION` | Installs that release, for example `v0.1.31`, and not the latest |
| `PUA_ANDROID_INSTALL_DIR` | Puts the binary in that folder |

To upgrade, run the same command again.

### Without a script

Download the file for your system from the [releases page](https://github.com/jbaehova/pua-android/releases):

| System | File |
| --- | --- |
| macOS, Apple silicon | `pua-android-darwin-arm64` |
| macOS, Intel | `pua-android-darwin-amd64` |
| Linux, x86-64 | `pua-android-linux-amd64` |
| Linux, ARM | `pua-android-linux-arm64` |
| Windows, x86-64 | `pua-android-windows-amd64.exe` |
| Windows, ARM | `pua-android-windows-arm64.exe` |

Compare it with `checksums.txt` (`shasum -a 256 <file>`, or `Get-FileHash <file>` in PowerShell), make it executable and put it on your PATH as `pua-android`. It is a single file.

Go users can run `go install github.com/jbaehova/pua-android/cmd/pua-android@latest`.

### If the shell does not find it

The folder is not on your PATH yet: open a new terminal, or run the binary by its full path (`~/.local/bin/pua-android doctor`). On Windows, `Get-Command pua-android` shows which copy runs, and an agent that is running holds the file open, so close it before you upgrade.

## adb

| System | Install adb |
| --- | --- |
| macOS | `brew install --cask android-platform-tools` |
| Windows | `winget install Google.PlatformTools` (Samsung phones also need the [Samsung USB driver](https://developer.samsung.com/android-usb-driver)) |
| Debian, Ubuntu | `sudo apt install adb` |
| Fedora | `sudo dnf install android-tools` |
| Arch | `sudo pacman -S android-tools` |

Or download [platform-tools](https://developer.android.com/tools/releases/platform-tools) from Google and put the folder on your PATH.

pua-android also finds adb outside your PATH (the `ADB` variable, an Android SDK, the usual install folders), so run `pua-android doctor` before you install another copy.

## On the phone

1. Turn on Developer options: Settings > About phone > Software information, tap **Build number** seven times.
2. Turn on **USB debugging** in Settings > Developer options.
3. On a Galaxy, turn off **Auto Blocker** (Settings > Security and privacy) if USB debugging is greyed out or commands are blocked.
4. Plug the phone in and tap **Allow** on the USB debugging prompt.

On Linux, a phone that shows as `no permissions` needs a udev rule and your user in the `plugdev` group: `pua-android doctor` prints the lines. `unauthorized` means the prompt on the phone was not answered, so unlock the phone and look for it.

Before you go on, read [Safety and limits](limits.md): it says what you hand over when you connect a phone.

Next: [Quick start](quickstart.md).

## Uninstall

```sh
pua-android stop                                   # end the session; apps get their sound back
claude mcp remove pua-android                      # and: codex mcp remove pua-android
adb shell rm -f /data/local/tmp/pua-server-*.jar /data/local/tmp/pua-server.log /data/local/tmp/pua-android-muted
rm ~/.local/bin/pua-android
rm -r ~/.config/pua-android ~/.cache/pua-android   # your limits, known phones, the last screens the CLI read
```

On Windows the binary is in `%LOCALAPPDATA%\Programs\pua-android` (also on your user PATH), and the other two folders are `%AppData%\pua-android` and `%LocalAppData%\pua-android`. Nothing else is left on the phone: there was never an app. If you no longer need debugging, run `pua-android wifi --off` before removing the binary, turn off USB debugging, and use "Revoke USB debugging authorizations" in Developer options to forget the computer.

## Build from source

You need Go (the version in `go.mod`).

```sh
git clone https://github.com/jbaehova/pua-android.git
cd pua-android
make build        # or: go build -o bin/ ./cmd/pua-android
bin/pua-android doctor
```

The phone-side server is a small Java program, committed as a built jar at `internal/phone/pua-server.jar` and embedded in the binary, so building the host needs only Go. To change the server, edit `server/` and run `make server`, which needs a JDK and the Android SDK (build-tools 36.0.0 and platform android-36), then `make build` again.

`make test` runs `go vet` and the tests. [CONTRIBUTING.md](../CONTRIBUTING.md) has the rest.
