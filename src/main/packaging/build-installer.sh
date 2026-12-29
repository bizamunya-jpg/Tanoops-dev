#!/usr/bin/env bash
# Builds the TanoOps installer for this computer's system with jpackage:
# .dmg on macOS, .msi on Windows (needs WiX 3 on the PATH), .deb on Linux.
#
# Usage: src/main/packaging/build-installer.sh <version> [app-image]
#   version    1.0.0 style (jpackage accepts no -SNAPSHOT or letters)
#   app-image  only the application folder, no installer (quick local check)
#
# Run after "mvn -Pinstaller package", which fills target/installer-input.
# Output: target/installer/
set -euo pipefail

VERSION=${1:-}
if ! [[ "$VERSION" =~ ^[1-9][0-9]*\.[0-9]+\.[0-9]+$ ]]; then
    echo "Usage: build-installer.sh <version like 1.0.0> [app-image]" >&2
    exit 2
fi

HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
INPUT=$ROOT/target/installer-input
DEST=$ROOT/target/installer
[ -f "$INPUT/tanoops.jar" ] || { echo "Run 'mvn -Pinstaller package' first ($INPUT/tanoops.jar is missing)" >&2; exit 2; }

# Windows paths for jpackage.exe when running in Git Bash.
native() { if command -v cygpath >/dev/null 2>&1; then cygpath -w "$1"; else printf '%s' "$1"; fi; }

if [ -n "${JAVA_HOME:-}" ]; then
    JPACKAGE="$JAVA_HOME/bin/jpackage"
else
    JPACKAGE=jpackage
fi

COMMON=(
    --name TanoOps
    --app-version "$VERSION"
    --vendor "Tano"
    --description "Deploy and run Tano apps on their own servers"
    --copyright "Tano"
    --input "$(native "$INPUT")"
    --main-jar tanoops.jar
    --main-class co.tano.tanoops.app.Main
    --dest "$(native "$DEST")"
    --java-options "-Dfile.encoding=UTF-8"
    --java-options "--enable-native-access=ALL-UNNAMED"
)

case "$(uname -s)" in
    Darwin)
        TYPE=dmg
        EXTRA=(--icon "$HERE/tanoops.icns" --mac-package-identifier co.tano.tanoops --mac-package-name TanoOps)
        ;;
    MINGW*|MSYS*|CYGWIN*)
        TYPE=msi
        # The upgrade code must never change: it lets a new version replace the old one.
        EXTRA=(--icon "$(native "$HERE/tanoops.ico")" --win-menu --win-menu-group TanoOps --win-shortcut
               --win-dir-chooser --win-per-user-install --win-upgrade-uuid 17A83C71-2DC1-4E17-958F-70A947EBA21E)
        ;;
    Linux)
        TYPE=deb
        EXTRA=(--icon "$HERE/tanoops.png" --linux-shortcut --linux-menu-group Development
               --linux-package-name tanoops)
        ;;
    *)
        echo "Unsupported system: $(uname -s)" >&2
        exit 2
        ;;
esac
if [ "${2:-}" = app-image ]; then
    TYPE=app-image
    EXTRA=("${EXTRA[@]:0:2}")   # the icon only
fi

rm -rf "$DEST"
"$JPACKAGE" --type "$TYPE" "${COMMON[@]}" "${EXTRA[@]}"
ls -l "$DEST"
