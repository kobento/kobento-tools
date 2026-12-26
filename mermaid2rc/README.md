# mermaid2rc

Mermaid → RemoteCompose: ` ```mermaid ` diagrams drawn with the document's own operations (shapes,
lines, words), not a picture of them, and no browser, Node or Mermaid CLI anywhere. Pure Kotlin on
the JVM; the parser and the layouts have no drawing in them.

```sh
./gradlew installDist test
build/install/mermaid2rc/bin/mermaid2rc in.mmd out.rc [--width 800] [--em 16] [--dark]
../cpp/build/rc2image/rc2image out.rc out.png
```

`in.mmd` may be Markdown: its first ` ```mermaid ` block is taken. An error says its line:
`in.mmd:3: not understood after “B”: “=> C”`.

## What it draws (v1)

- **`flowchart` / `graph`** `TD`/`TB`, `BT`, `LR`, `RL`. Nodes `[rect]`, `(rounded)`, `([stadium])`,
  `{diamond}`, `((circle))`, `[[subroutine]]`, `[(cylinder)]`, `{{hexagon}}`, `[/lean/]`; quoted labels
  holding `()[]{}:/`, `<br>`, entities. Edges `-->`, `---`, `-.->`, `==>`, `--x`, `--o`, `<-->`, `~~~`
  (laid out, not drawn), longer ones; labels `-->|label|` and `-- label -->`; chains and `&`.
  `subgraph id [Title] … end`, nested. `classDef`, `class`, `:::`, `style` (fill, stroke,
  stroke-width, color); `linkStyle`, `click`, `direction` read and left.
- **`sequenceDiagram`**: `participant` / `actor`, `as` aliases, `autonumber`, `title`; messages
  `->>`, `-->>`, `->`, `-->`, `-x`, `--x`, `-)`, `--)` (activation `+`/`-` read, not drawn);
  `Note left of / right of / over A[,B]`; `loop`, `alt`/`else`, `opt`, `par`/`and`, `critical`/`option`,
  `break`, `rect rgb(…)` frames, nested.

Any other kind (pie, gantt, class…) is an error on its first line, never a crash.

## How

- `Mermaid.kt`: the parser, to a typed diagram (`Flowchart`, `Sequence`), with errors by line.
  Bounded (`Limits`): source length, lines, nodes, edges, participants, messages, nesting, label
  length; past them, an error, so that nothing after can take long.
- `FlowLayout.kt`: layered, deterministic. Cycles broken walking in the order written; layers by
  longest path (an edge's length counts); points where an edge crosses a layer; nodes ordered by
  their neighbours (sweeps down and up, the fewest crossings kept), a subgraph's together; placed
  toward their neighbours, never closer than they may be; edges as cubic curves leaving and arriving
  along the flow, one port each; an edge back bowed aside; labels where they cover nothing.
- `SequenceLayout.kt`: evenly spaced columns, as far apart as names and messages want, spread to the
  width given or their words wrapped to it; a row per message, as deep as its words.
- `Scene.kt`: what is drawn (`Figure`, `Stroke`, `Words`), colours as roles; `fit` (smaller, never
  larger); `SceneCache` (by source, width, size and metrics); `Metrics`: the host's text widths.
- `RcRender.kt`: a scene into a `RemoteComposeWriter`, in a `Theme`: curves flattened, dashes cut,
  diamonds as a turned square, arrowheads filled with lines (no path data needed).

rcdraft takes it in as a sibling build (`includeBuild("../kobento-tools/mermaid2rc")`) and draws
` ```mermaid ` blocks with it, in its own colours and with its own text measures.
