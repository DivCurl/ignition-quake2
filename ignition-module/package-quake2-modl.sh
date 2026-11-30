#!/bin/bash
# package-quake2-modl.sh
# Packages the Quake II Perspective Ignition module into a deployable .modl file.
#
# Run from the repo root or the ignition-module directory:
#   bash ignition-module/package-quake2-modl.sh
#
# Requires: zip, xmllint (or falls back to grep/sed for version parsing)
# Staging is done in /tmp to avoid file-lock conflicts with open editors.
# Output: ignition-module/build/quake2-perspective-vX.Y.Z.modl
#         ignition-module/build/quake2-perspective-vX.Y.Z-signed.modl  (if a signing keystore exists)
#
# Signing: if signing/quake2-signing.p12 (or $QUAKE2_SIGNING_KEYSTORE) exists, the module is also
# signed via signing/sign-modl.sh. Create a keystore once with signing/new-signing-cert.sh.
# Pass --no-sign to skip signing.
#
# Target Ignition line (--target):
#   8.3   (default) requires Ignition 8.3.0+, as declared in module.xml
#   2027  declares Ignition 2027.2.0+ (2027.x gateways refuse 8.3-declared modules). Same compiled
#         code as the 8.3 build (compiled against the 8.3 SDK); passes the smoke test on
#         2027.2.0-beta2 (scripts/test-ignition-versions). Not compiled against the 2027 SDK.
#         Output: quake2-perspective-vX.Y.Z-ign2027.modl (and -ign2027-signed.modl)
#
# Usage: bash ignition-module/package-quake2-modl.sh [--no-sign] [--target 8.3|2027]

set -e

# Declared minimum Ignition version for the 2027.x build.
IGN2027_MIN_VERSION="2027.2.0"

NO_SIGN=0
TARGET="8.3"
while [ $# -gt 0 ]; do
    case "$1" in
        --no-sign) NO_SIGN=1 ;;
        --target)  TARGET="${2:-}"; shift ;;
        *) echo "ERROR: unknown option $1 (use --no-sign, --target 8.3|2027)" >&2; exit 1 ;;
    esac
    shift
done
case "$TARGET" in 8.3|2027) ;; *) echo "ERROR: --target must be 8.3 or 2027" >&2; exit 1 ;; esac

command -v zip >/dev/null || { echo "ERROR: 'zip' not found - install it (e.g. apt install zip)." >&2; exit 1; }

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"   # <repo>/ignition-module/
SRC="$(dirname "$SCRIPT_DIR")"                                # <repo>/
OUT="$SCRIPT_DIR/build"                                       # <repo>/ignition-module/build/
STAGE="/tmp/quake2-modl-stage"                                  # staging area

# Read version from module.xml
if command -v xmllint &>/dev/null; then
    VER=$(xmllint --xpath 'string(/modules/module/version)' "$SCRIPT_DIR/module.xml")
else
    VER=$(sed -n 's:.*<version>\(.*\)</version>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
fi
if [ "$TARGET" = "2027" ]; then
    MIN_IGN="$IGN2027_MIN_VERSION"; SUFFIX="-ign2027"
else
    MIN_IGN=$(sed -n 's:.*<requiredIgnitionVersion>\(.*\)</requiredIgnitionVersion>.*:\1:p' "$SCRIPT_DIR/module.xml" | head -1)
    SUFFIX=""
fi

echo ""
echo "============================================================"
echo "  Quake II Perspective Module Packager  v$VER"
echo "============================================================"
echo "  Target:  Ignition $TARGET (requires $MIN_IGN+)"
echo "  Source:  $SRC"
echo "  Stage:   $STAGE"
echo "  Output:  $OUT"
echo "============================================================"
if [ "$TARGET" = "2027" ]; then
    echo "  2027.x build: the 8.3 build's code with the declared version changed;"
    echo "  smoke-tested on 2027.2.0-beta2, not compiled against the 2027 SDK."
fi
echo ""

# Clean and create staging dir
rm -rf "$STAGE"
mkdir -p "$STAGE"

# Ensure output dir exists
mkdir -p "$OUT"

# Copy module files into staging dir
# gateway.jar plus its runtime jars (headless-renderer, Chicory, ASM), which the gateway build
# copies to gateway/target/lib/ as <groupId>.<artifactId>.jar. Every jar module.xml lists must exist.
cp "$SCRIPT_DIR/module.xml" "$STAGE/module.xml"
for JAR in $(sed -n 's:.*<jar scope="[A-Z]*">\(.*\)</jar>.*:\1:p' "$SCRIPT_DIR/module.xml"); do
    if [ "$JAR" = "gateway.jar" ]; then FROM="$SCRIPT_DIR/gateway/target/gateway.jar"; else FROM="$SCRIPT_DIR/gateway/target/lib/$JAR"; fi
    [ -f "$FROM" ] || { echo "ERROR: missing $FROM - build the module first (scripts/build-engine.sh, then mvn package in ignition-module/)" >&2; exit 1; }
    cp "$FROM" "$STAGE/$JAR"
done

# Target line: set the declared minimum Ignition version in the STAGED module.xml only
sed -i.bak "s:<requiredIgnitionVersion>[^<]*</requiredIgnitionVersion>:<requiredIgnitionVersion>$MIN_IGN</requiredIgnitionVersion>:" "$STAGE/module.xml"
rm -f "$STAGE/module.xml.bak"

echo "Staged files:"
ls -lh "$STAGE"

# Zip staged files and copy as .modl
ZIP="/tmp/quake2-perspective-v$VER$SUFFIX.zip"
MODL="$OUT/quake2-perspective-v$VER$SUFFIX.modl"

rm -f "$ZIP" "$MODL" "${MODL%.modl}-signed.modl"   # never leave a stale signed build behind
(cd "$STAGE" && zip -q "$ZIP" *)
cp "$ZIP" "$MODL"

echo ""
echo "Done! Modl file:"
ls -lh "$MODL"

# Sign (optional)
KEYSTORE="${QUAKE2_SIGNING_KEYSTORE:-$SCRIPT_DIR/signing/quake2-signing.p12}"
if [ $NO_SIGN -eq 1 ]; then
    echo "Skipping signing (--no-sign)."
elif [ -f "$KEYSTORE" ]; then
    bash "$SCRIPT_DIR/signing/sign-modl.sh" "$MODL" \
        || { echo "Signing failed; the unsigned module above is still available." >&2; exit 1; }
else
    echo "Module is UNSIGNED (no keystore at $KEYSTORE)."
    echo "To produce a signed module, run once:  bash ignition-module/signing/new-signing-cert.sh"
fi
