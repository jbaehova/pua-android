#!/bin/sh
# Installs pua-android on macOS or Linux by downloading the release binary for this machine.
#
#   curl -fsSL https://raw.githubusercontent.com/jbaehova/pua-android/main/scripts/install.sh | sh
#
# Environment:
#   PUA_ANDROID_VERSION      release tag to install, for example v0.1.0 (default: the latest release)
#   PUA_ANDROID_INSTALL_DIR  where to put the binary (default: ~/.local/bin)
#
# On Windows use install.ps1 instead.
set -eu

REPO="jbaehova/pua-android"

say() { printf '%s\n' "$*"; }
fail() { printf 'error: %s\n' "$*" >&2; exit 1; }

# Everything runs inside main, so a download that stops halfway cannot run half a script.
main() {
  os=$(uname -s)
  case "$os" in
    Darwin) os=darwin ;;
    Linux) os=linux ;;
    MINGW* | MSYS* | CYGWIN*)
      fail "this script is for macOS and Linux. On Windows run in PowerShell: irm https://raw.githubusercontent.com/$REPO/main/scripts/install.ps1 | iex" ;;
    *) fail "unsupported system: $os" ;;
  esac

  arch=$(uname -m)
  case "$arch" in
    x86_64 | amd64) arch=amd64 ;;
    arm64 | aarch64) arch=arm64 ;;
    *) fail "unsupported CPU: $arch" ;;
  esac
  # A shell running under Rosetta on Apple silicon reports x86_64.
  if [ "$os" = darwin ] && [ "$arch" = amd64 ]; then
    if [ "$(sysctl -n sysctl.proc_translated 2>/dev/null || echo 0)" = "1" ]; then arch=arm64; fi
  fi

  asset="pua-android-$os-$arch"
  version="${PUA_ANDROID_VERSION:-}"
  if [ -n "$version" ]; then
    base="https://github.com/$REPO/releases/download/$version"
  else
    base="https://github.com/$REPO/releases/latest/download"
  fi

  if command -v curl >/dev/null 2>&1; then
    fetch() { curl -fsSL --retry 2 -o "$2" "$1"; }
  elif command -v wget >/dev/null 2>&1; then
    fetch() { wget -q -O "$2" "$1"; }
  else
    fail "curl or wget is needed to download pua-android"
  fi

  if command -v sha256sum >/dev/null 2>&1; then
    sha256() { sha256sum "$1" | awk '{print $1}'; }
  elif command -v shasum >/dev/null 2>&1; then
    sha256() { shasum -a 256 "$1" | awk '{print $1}'; }
  else
    fail "sha256sum or shasum is needed to verify the download"
  fi

  tmp=$(mktemp -d)
  trap 'rm -rf "$tmp"' EXIT INT TERM

  say "Downloading $asset (${version:-latest release})"
  fetch "$base/$asset" "$tmp/$asset" \
    || fail "could not download $base/$asset. Check that a release exists: https://github.com/$REPO/releases"
  fetch "$base/checksums.txt" "$tmp/checksums.txt" \
    || fail "could not download $base/checksums.txt"

  want=$(awk -v f="$asset" '{ n = $2; sub(/^\*/, "", n); if (n == f) { print $1; exit } }' "$tmp/checksums.txt")
  [ -n "$want" ] || fail "checksums.txt has no entry for $asset"
  got=$(sha256 "$tmp/$asset")
  if [ "$want" != "$got" ]; then
    # Without a pinned version the two files come from "latest" one after the other, and a release published in
    # between leaves them from different versions.
    [ -n "$version" ] || fail "checksum mismatch for $asset (expected $want, got $got). A new release may have come out during the download: run the installer again"
    fail "checksum mismatch for $asset (expected $want, got $got)"
  fi

  dir="${PUA_ANDROID_INSTALL_DIR:-$HOME/.local/bin}"
  mkdir -p "$dir" || fail "could not create $dir"
  chmod 755 "$tmp/$asset"
  # Move within the target directory, so a running copy is replaced in one step.
  cp "$tmp/$asset" "$dir/.pua-android.new" || fail "could not write to $dir"
  mv -f "$dir/.pua-android.new" "$dir/pua-android"

  say "Installed $("$dir/pua-android" --version 2>/dev/null || echo pua-android) to $dir/pua-android"

  case ":$PATH:" in
    *":$dir:"*) ;;
    *)
      say ""
      say "$dir is not on your PATH. Add this line to your shell profile (for example ~/.zshrc or ~/.bashrc):"
      say "  export PATH=\"$dir:\$PATH\""
      ;;
  esac

  if ! command -v adb >/dev/null 2>&1; then
    say ""
    say "adb was not found. pua-android needs it to reach the phone:"
    if [ "$os" = darwin ]; then
      say "  brew install --cask android-platform-tools"
    else
      say "  sudo apt install adb          (Debian, Ubuntu)"
      say "  sudo dnf install android-tools  (Fedora)"
      say "  sudo pacman -S android-tools    (Arch)"
    fi
  fi

  say ""
  say "Next: plug in the phone with USB debugging on, then run"
  say "  pua-android doctor"
}

main "$@"
