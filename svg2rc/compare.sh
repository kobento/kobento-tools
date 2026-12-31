#!/bin/sh
# svg2rc beside rsvg-convert: each SVG given made a .rc (svg2rc), drawn by rc2image (../cpp, built), and drawn
# by rsvg-convert at the same size; then a picture of the two side by side and how far apart they are.
#   ./compare.sh OUT_DIR a.svg b.svg …     (needs: ./gradlew installDist, ../cpp/build/rc2image, rsvg-convert, ImageMagick)
set -e
here=$(cd "$(dirname "$0")" && pwd)
out=$1; shift
mkdir -p "$out"
rc2image=${RC2IMAGE:-$here/../cpp/build/rc2image/rc2image}
[ -x "$rc2image" ] || rc2image=$here/../../kobento-tools/cpp/build/rc2image/rc2image
width=${WIDTH:-400}
printf '%-44s %8s %8s  %s\n' file "rmse%" "diff%" "not drawn"
for svg in "$@"; do
  n=$(basename "$svg" .svg)
  said=$("$here/build/install/svg2rc/bin/svg2rc" "$svg" "$out/$n.rc" --width "$width" --background "#ffffff" 2>&1) || { echo "$n: $said"; continue; }
  "$rc2image" "$out/$n.rc" "$out/$n-rc.png" >/dev/null 2>&1 || { echo "$n: rc2image failed"; continue; }
  size=$(magick identify -format '%w %h' "$out/$n-rc.png")
  w=${size% *}; h=${size#* }
  rsvg-convert -w "$w" -h "$h" -b white "$svg" -o "$out/$n-ref.png" 2>/dev/null || { echo "$n: rsvg-convert failed"; continue; }
  rmse=$(magick compare -metric RMSE "$out/$n-rc.png" "$out/$n-ref.png" null: 2>&1 | sed -E 's/.*\(([0-9.e-]+)\).*/\1/')
  ae=$(magick compare -metric AE -fuzz 12% "$out/$n-rc.png" "$out/$n-ref.png" null: 2>&1 | awk '{print $1}')
  pct=$(awk -v a="$ae" -v w="$w" -v h="$h" 'BEGIN{printf "%.2f", 100*a/(w*h)}')
  magick "$out/$n-rc.png" "$out/$n-ref.png" -compose difference -composite -negate "$out/$n-diff.png"
  magick "$out/$n-ref.png" "$out/$n-rc.png" "$out/$n-diff.png" -bordercolor '#888' -border 1 +append "$out/$n-side.png"
  printf '%-44s %8s %8s  %s\n' "$n" "$(awk -v r="$rmse" 'BEGIN{printf "%.2f", 100*r}')" "$pct" "$(echo "$said" | sed -n 's/.*not drawn: //p')"
done
