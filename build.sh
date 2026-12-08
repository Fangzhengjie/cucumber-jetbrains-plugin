#!/bin/sh
#
# Convenience wrapper around the Gradle build (./gradlew buildPlugin coreTests),
# the macOS and Linux counterpart of build.ps1.
#
# Usage:
#   sh build.sh                                   # tests + the plugin zip
#   sh build.sh -project DIR[,DIR...]             # also check those projects' steps
#   sh build.sh -ide-home DIR                     # IDE to build against / install into
#   sh build.sh -install                          # copy into the IDE plugin directory
#   sh build.sh -skip-tests                       # skip CoreTests
#
# -install unpacks build/distributions/cucumber-jetbrains-plugin-<version>.zip and
# copies it into the IDE plugin directory (the IDE must not be running):
#   macOS  ~/Library/Application Support/JetBrains/<dataDirectoryName>/plugins
#   Linux  ~/.local/share/JetBrains/<dataDirectoryName>/plugins
#
# Sourcing the file (`. ./build.sh`) defines the helpers without running the build,
# which keeps them testable.
set -eu

root=$(cd "$(dirname "$0")" && pwd)
distributions="$root/build/distributions"

usage() {
  sed -n '3,18p' "$0" | sed 's/^# \{0,1\}//'
}

# The pluginVersion from gradle.properties.
plugin_version() {
  sed -n 's/^[[:space:]]*pluginVersion[[:space:]]*=[[:space:]]*//p' "$root/gradle.properties"
}

# macOS or Linux, so the plugin directory and IDE search paths match the platform.
os_kind() {
  case $(uname -s) in
    Darwin) echo mac ;;
    Linux) echo linux ;;
    *) echo "unsupported OS: $(uname -s)" >&2; exit 1 ;;
  esac
}

# One string field of an IDE product-info.json, e.g. name or dataDirectoryName.
product_field() {
  sed -n 's/.*"'"$2"'"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' "$1/product-info.json" |
    head -1
}

# The first JetBrains IDE whose home holds a product-info.json, or nothing.
find_ide() {
  candidates="IntelliJ IDEA RustRover GoLand PyCharm WebStorm Rider CLion RubyMine"
  bases=""
  case $(os_kind) in
    mac) bases="/Applications" ;;
    linux) bases="/opt $HOME/Applications $HOME/.local/share/JetBrains/Toolbox/apps" ;;
  esac
  for base in $bases; do
    [ -d "$base" ] || continue
    for name in $candidates; do
      for dir in "$base/$name"*; do
        if [ -f "$dir/product-info.json" ]; then
          echo "$dir"
          return 0
        fi
      done
    done
  done
  return 0
}

# Where the plugin goes for this IDE home on this platform.
plugins_dir() {
  data=$(product_field "$1" dataDirectoryName)
  [ -n "$data" ] || {
    echo "no dataDirectoryName in $1/product-info.json" >&2
    exit 1
  }
  case $(os_kind) in
    mac) echo "$HOME/Library/Application Support/JetBrains/$data/plugins" ;;
    linux) echo "$HOME/.local/share/JetBrains/$data/plugins" ;;
  esac
}

# Whether a process runs from the IDE home (the install would be overwritten live).
ide_running() {
  pgrep -f -- "$1" >/dev/null 2>&1
}

# Extract the plugin zip next to itself, replacing any earlier extraction.
unpack_zip() {
  rm -rf "$distributions/cucumber-jetbrains-plugin"
  if command -v unzip >/dev/null 2>&1; then
    unzip -q "$1" -d "$distributions"
  else
    python3 -c 'import sys, zipfile; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])' "$1" \
      "$distributions"
  fi
}

# Unpack the built zip and copy it into the IDE plugin directory.
install_plugin() {
  ide=${1:-$(find_ide)}
  [ -n "$ide" ] || {
    echo "No JetBrains IDE found; pass -ide-home." >&2
    exit 1
  }
  name=$(product_field "$ide" name)
  if ide_running "$ide"; then
    echo "$name is running; close it before -install (or install the zip from disk)." >&2
    exit 1
  fi
  zip="$distributions/cucumber-jetbrains-plugin-$(plugin_version).zip"
  [ -f "$zip" ] || {
    echo "missing $zip; run the build first" >&2
    exit 1
  }
  unpack_zip "$zip"
  target=$(plugins_dir "$ide")/cucumber-jetbrains-plugin
  rm -rf "$target"
  mkdir -p "$(dirname "$target")"
  cp -R "$distributions/cucumber-jetbrains-plugin" "$target"
  echo "Installed into $target"
}

main() {
  ide_home=""
  projects=""
  install=0
  skip_tests=0
  while [ "$#" -gt 0 ]; do
    case "$1" in
      -project)
        projects=${2:?-project needs a directory}
        shift 2
        ;;
      -ide-home)
        ide_home=${2:--ide-home needs a directory}
        shift 2
        ;;
      -install) install=1; shift ;;
      -skip-tests) skip_tests=1; shift ;;
      -h | --help)
        usage
        exit 0
        ;;
      *)
        echo "unknown option: $1" >&2
        usage >&2
        exit 2
        ;;
    esac
  done

  gradle_args="buildPlugin --console=plain -q"
  if [ "$skip_tests" -eq 0 ]; then
    gradle_args="$gradle_args coreTests"
  fi
  if [ -n "$ide_home" ]; then
    gradle_args="$gradle_args -PplatformLocalPath=$ide_home"
  fi
  if [ -n "$projects" ]; then
    gradle_args="$gradle_args -PcucumberProjects=$projects"
  fi
  # shellcheck disable=SC2086 # the argument list is meant to word-split
  sh "$root/gradlew" -p "$root" $gradle_args

  zip="$distributions/cucumber-jetbrains-plugin-$(plugin_version).zip"
  [ -f "$zip" ] || {
    echo "missing $zip after the build" >&2
    exit 1
  }
  unpack_zip "$zip"
  echo "Plugin: $zip"
  if [ "$install" -eq 1 ]; then
    install_plugin "$ide_home"
  fi
}

# Only build when run, not when sourced for testing.
if [ "${0##*/}" = "build.sh" ]; then
  main "$@"
fi