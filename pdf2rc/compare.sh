#!/bin/sh
# compare.sh IN.pdf [WIDTH]: converts IN.pdf's first page, renders the document (rc2image) and
# PDFBox's own picture of the page side by side into out/NAME.png, and says how far apart they are.
# Needs: ./gradlew installDist, ../cpp built (rc2image), python3 with Pillow.
set -e
here=$(cd "$(dirname "$0")" && pwd)
name=$(basename "$1" .pdf)
width=${2:-1000}
mkdir -p "$here/out"
"$here/build/install/pdf2rc/bin/pdf2rc" "$1" "$here/out/$name.rc" --width "$width" --pages 1 --reference "$here/out/$name.ref.png"
"$here/../cpp/build/rc2image/rc2image" "$here/out/$name.rc" "$here/out/$name.rc.png" > /dev/null
python3 - "$here/out/$name" <<'PY'
import sys
from PIL import Image, ImageChops, ImageStat
a = Image.open(sys.argv[1] + ".ref.png").convert("RGB")
b = Image.open(sys.argv[1] + ".rc.png").convert("RGB")
w, h = min(a.width, b.width), min(a.height, b.height)
a, b = a.crop((0, 0, w, h)), b.crop((0, 0, w, h))
both = Image.new("RGB", (2 * w, h))
both.paste(a, (0, 0)); both.paste(b, (w, 0))
both.save(sys.argv[1] + ".png")
print("%s.png: PDFBox left, RemoteCompose right; mean difference %.2f of 255" % (sys.argv[1], sum(ImageStat.Stat(ImageChops.difference(a, b)).mean) / 3))
PY
