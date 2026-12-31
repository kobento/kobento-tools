# svg2rc

SVG → RemoteCompose: an SVG's shapes drawn with the document's own operations (paths, their paints,
clips, words), not a picture of them. Pure Kotlin, no browser, no AWT, no JDK XML: the same source
runs on the JVM and on Android (its own small XML reader, `Xml.kt`).

```sh
./gradlew installDist test
build/install/svg2rc/bin/svg2rc in.svg out.rc [--width 800] [--background #ffffff]
../cpp/build/rc2image/rc2image out.rc out.png
./compare.sh OUT_DIR a.svg b.svg …   # beside rsvg-convert's drawing of each, with a difference picture
```

The command says what it drew and what it did not:

```
out.rc: 18307 bytes, 41 fill, 23 stroke, 6 text, 1 clip; not drawn: filter (1), image (1)
```

## What it draws

| | |
|---|---|
| Shapes | `path` (every command, relative and absolute; arcs made cubic curves; numbers written together, `1.5.5`, flags `011`), `rect` (rounded), `circle`, `ellipse`, `line`, `polyline`, `polygon` |
| Structure | `g`, `a`, `switch` (its first child), nested `svg` (clipped to its viewport), `use` of what the drawing defines (`href`, `xlink:href`; `symbol` and `svg` with their viewBox), `defs` |
| Placement | `transform` (matrix, translate, scale, rotate about a point, skewX, skewY), `viewBox`, `preserveAspectRatio` (align, meet, slice, none), lengths in px, pt, pc, mm, cm, in, em, ex, % |
| Paint | `fill`, `stroke` and their opacities, `opacity`, `currentColor`, every CSS colour form (hex 3/4/6/8, `rgb()`, `rgba()`, `hsl()`, `hsla()`, the 148 names), `fill-rule`, `stroke-width`, `-linecap`, `-linejoin`, `-miterlimit`, `-dasharray`, `-dashoffset`; `display`, `visibility` |
| Gradients | `linearGradient`, `radialGradient`: stops (colour, opacity), `gradientUnits` (both), `gradientTransform`, `spreadMethod` (pad, repeat, reflect), `href` to another's stops and attributes. A linear gradient is exact under any transform; a radial one stretched or slanted is drawn in its own space, the shape brought into it |
| Clips | `clipPath` (its shapes' union, their transforms, `clipPathUnits` both, `clip-rule`), `use` in it |
| Text | `text`, `tspan` (x, y, dx, dy), `font-family` (serif, sans-serif, monospace, by name), `font-size`, `font-weight`, `font-style`, the `font` shorthand, `text-anchor`, `dominant-baseline`; spaces as SVG collapses them. A line of one run is placed by the player, which measures its own face; runs one after another by the host's `Metrics` |
| Style | presentation attributes, `style="…"`, `<style>` rules with simple selectors (`*`, `tag`, `.class`, `#id`, `tag.class`, lists), by specificity and order, `inherit` |

## What it does not draw

Counted and reported (`Picture.skipped`), never an error: `filter`, `mask`, `pattern` (its fallback colour
if one is given), markers, `image`, `foreignObject`, `textPath`, scripts (never run), animation, style rules with
combinators or pseudo-classes, a radial gradient's focus (drawn from its centre), letter-spacing, a position per
letter (the first taken), `non-scaling-stroke`, `paint-order`. A group's `opacity` is given to each shape in it
(where they overlap, they show through one another).

Bounded: 100 000 elements, 256 deep in XML, 64 deep in groups and `use`, 200 000 operations drawn (a `use` of a
`use` of …, the "billion laughs" of SVG, is cut there). No entity but XML's five and numeric ones is expanded, and
nothing is fetched.

## As a library

```kotlin
val picture = SvgReader.read(svgText, metrics)      // or SvgException: not XML, not an SVG
picture.draw(writer, x, y, width, height)           // into a writer of yours, scaled to the box, clipped to it
picture.width; picture.height; picture.title; picture.skipped
val (bytes, _) = svgToRc(svgText, width = 800f)     // a document of its own
```

A `Picture` is its operations in its own units: read once, drawn as often as needed at any size. `draw` sets
the paint as it goes and leaves it plain (no shader, no dash), so a host that tracks its paint should forget it.

- `Xml.kt`: the XML reader. `Css.kt`: colours and style sheets. `Geometry.kt`: affine maps, paths (with their
  boxes, curves by their extremes), shapes and path data. `SvgReader.kt`: the SVG read into operations.
  `Picture.kt`: the operations, and their writing into a `RemoteComposeWriter`.

rcdraft takes it in as a sibling build (`includeBuild("../kobento-tools/svg2rc")`) and draws its SVG pictures
(the illustrator's) with it, as vectors.
