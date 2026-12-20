# pdf2rc

PDF → RemoteCompose: a PDF's pages as drawing operations, not pictures of them.

- **Shapes** are paths, filled and stroked as the PDF says, clipped as it says.
- **Text** is its glyphs' outlines, taken from the PDF's own fonts: it looks as it does in the
  PDF whatever fonts the player has, and stays sharp at any size. Each outline is written once, in
  its font's units, and drawn wherever the glyph stands by a scale and a move; glyphs that follow
  one another on a line share one scale. About 20 bytes a glyph, plus the outlines.
- **Pictures** are carried as they are (a JPEG's bytes untouched; anything else as PNG).
- **Gradients** along a line or between two circles are the player's own.

```sh
./gradlew installDist
build/install/pdf2rc/bin/pdf2rc in.pdf out.rc [--width 1200] [--first 1] [--pages 50] [--reference ref.png]
./compare.sh in.pdf        # beside PDFBox's own picture of the page (needs ../cpp built)
```

The document holds the pages one under the other, `--width` pixels across. The command says what
it drew and what it left out:

```
out.rc: 1000x1295 px, 132510 bytes. 1 page(s): 4219 glyphs (115 outlines), 0 paths, 0 images
```

## What is not drawn

Counted and reported, never silently: other gradients (meshes, function-based), tiled patterns
(filled grey), stencil and soft masks, blend modes, dashes (drawn solid), text used only as a clip.
A group with an opacity gives it to each thing in it (where they overlap, they show through one
another). Text is not selectable or searchable: it is outlines.

## Comparing two versions

```sh
build/install/pdf2rc/bin/pdf2rc diff OLD.pdf NEW.pdf OUT.rc [--width N] [--pages N] [--inline] [--list]
```

Two versions of a PDF compared by their text (`PdfDiff.kt`), as one document: OLD on the left
with the words that left it in red, NEW on the right with those that came in green, page beside
page. `--inline` shows NEW alone, with a red mark where words left and none took their place.
`--list` also prints the changes as text, by page.

The words are compared in reading order through the whole document (Myers' shortest edit), so
text that only moved down a page under an insertion is not marked. Only text is compared: not
pictures, drawings, colours or fonts, nor a scan without a text layer. The converted document
holds no text itself (its text is outlines), which is why the comparison starts from the PDFs:
`PdfDiff.words` gives each word with its place on the page, and `PdfDiff.compare` the edit.

## As a library, and on Android

`Pdf2Rc.convert(pdf, width)` makes a whole document; `Pdf2Rc.page(writer, RcPage(writer, stats),
page, x, y, width)` draws one page with a writer of yours, inside a canvas (a panel with its own
header, pages in a part that scrolls).

The converter is two files that know nothing of the platform: `RcPage.kt` (what is written) and
`PdfToRc.kt` (PDFBox walking the page). `Platform.kt` holds what PDFBox names with the platform's
own types (a point, a fill rule, a glyph's outline, a picture). PDFBox 2.0 is used because
[PdfBox-Android](https://github.com/TomRoush/PdfBox-Android) follows it: an Android app compiles
the same two files with `org.apache.pdfbox` renamed to `com.tom_roush.pdfbox` and a `Platform.kt`
of its own (see rcgoogle's `app/build.gradle.kts`).
