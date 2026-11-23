#!/usr/bin/env sh
set -eu

cd "$(dirname "$0")"

native_image=${JAVA_HOME:+$JAVA_HOME/bin/}native-image
if ! version=$("$native_image" --version 2>/dev/null); then
  echo 'Set JAVA_HOME to GraalVM 25 or put its native-image on PATH.' >&2
  exit 1
fi
case "$version" in
  'native-image 25.'* | 'native-image 25 '*) ;;
  *) printf 'GraalVM 25 is required; found %s\n' "$version" >&2; exit 1 ;;
esac

out=${MILL_OUTPUT_DIR:-out}
./mill modules.salad.cli.assembly
mkdir -p "$out/native"
exec "$native_image" --no-fallback --exact-reachability-metadata \
  --enable-native-access=ALL-UNNAMED \
  -cp "$out/modules/salad/cli/assembly.dest/out.jar" -o "$out/native/salad" salad.cli.Main
