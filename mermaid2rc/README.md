# mermaid2rc

Mermaid → RemoteCompose: ` ```mermaid ` diagrams of every kind drawn with the document's own operations (shapes,
lines, words), not a picture of them, and no browser, Node or Mermaid CLI anywhere. Pure Kotlin on
the JVM; the parser and the layouts have no drawing in them.

```sh
./gradlew installDist test
build/install/mermaid2rc/bin/mermaid2rc in.mmd out.rc [--width 800] [--em 16] [--dark] [--square]
../cpp/build/rc2image/rc2image out.rc out.png
```

Edges between boxes are drawn as smooth curves along their routes; `--square` draws them with
square bends (in code: `Drawing.curves = false`).

`in.mmd` may be Markdown: its first ` ```mermaid ` block is taken. An error says its line:
`in.mmd:3: not understood after “B”: “=> C”`.

## What it draws

Every kind Mermaid has (zenuml, a plugin, aside), each from its own syntax. A source may begin with
front matter (`---` / `title: …` / `---`): its title is drawn over the diagram.

| Kind | What is read |
|---|---|
| `flowchart` / `graph` | All directions; shapes `[ ]` `( )` `([ ])` `{ }` `(( ))` `[[ ]]` `[( )]` `{{ }}` `[/ /]`, and Mermaid 11's `A@{ shape: cyl, label: "…" }`; quoted labels, `<br>`, entities, Markdown strings; edges `-->` `---` `-.->` `==>` `--x` `--o` `<-->` `~~~`, longer ones, labels `-->\|x\|` and `-- x -->`, edge ids `e1@-->`; chains, `&`; nested `subgraph`s, edges to a subgraph (drawn to its border); `classDef`, `class`, `:::`, `style`, `linkStyle` |
| `sequenceDiagram` | `participant` / `actor` / `as` / `create`; `->>` `-->>` `->` `-->` `-x` `--x` `-)` `--)` `<<->>` `<<-->>`; activations (`+`/`-`, `activate`); `box … end`; notes; `loop` `alt`/`else` `opt` `par`/`and` `critical`/`option` `break` `rect`; `autonumber` |
| `stateDiagram-v2` | `[*]` start and end (per composite), `-->` with labels, `state "…" as S`, descriptions, composite states as boxes, `<<choice>>` `<<fork>>` `<<join>>`, notes (one line or `end note`), `direction` |
| `classDiagram` | `class X { … }`, `X : member`, fields and methods in parts, `<<interface>>`, generics `~T~`, every relation (`<\|--` `*--` `o--` `-->` `..>` `..\|>` `--` `..`) with multiplicities and labels, `namespace`, notes |
| `erDiagram` | Entities with attributes (type, name, PK/FK/UK, comment) in columns; `\|\|` `\|o` `}\|` `}o` ends (crow's feet), identifying `--` and not `..` |
| `requirementDiagram` | The six requirement types and `element`, their fields; `- satisfies ->`, `<- copies -`, … |
| `C4Context` … `C4Deployment` | `Person`, `System`, `Container`, `Component` (`Db`, `Queue`, `_Ext`), boundaries and deployment nodes (dashed), `Rel` / `BiRel` / `Rel_Back` with technology |
| `architecture-beta` | `group`, `service` (icon as its shape), `junction`, edges with sides and arrows, edges to groups |
| `gantt` | `dateFormat` (dayjs tokens), `axisFormat` (strftime), `excludes weekends`, sections, tasks with ids, dates, durations, `after`, `until`, `done` `active` `crit` `milestone` |
| `pie` | Slices, `showData`, title |
| `quadrantChart` | Axes, the four quadrants, points with colour and radius, `classDef` |
| `xychart-beta` | Categories or a numeric axis, axis titles and ranges, `bar` and `line` series, `horizontal` |
| `radar-beta` | Axes, curves (by position or by axis), `max`, `min`, `ticks`, `graticule`, `showLegend` |
| `sankey-beta` | CSV flows (quoted names, `""`) |
| `treemap-beta` | Sections and leaves by indentation, values |
| `timeline` | Sections, periods, events (on one line or several) |
| `journey` | Sections, tasks, scores, actors |
| `kanban` | Columns, cards, their `ticket`, `assigned`, `priority` |
| `gitGraph` | `commit` (id, tag, type), `branch` (order), `checkout`/`switch`, `merge`, `cherry-pick`; `LR`/`TB` |
| `mindmap` | A root and its branches by indentation, shapes `[ ]` `( )` `(( ))` `)) ((` `) (` `{{ }}` |
| `block-beta` | `columns`, spans `a:2`, `space`, nested `block … end`, shapes, edges, styles |
| `packet-beta` | Bit ranges, single bits, `+n` lengths, over rows of 32 |

Anything a kind does not draw (clicks, links, icons, accessibility text) is read and left, without
failing. What it cannot read is an error with its line, never a crash; a source past the limits is
refused before it is laid out.

## How

- `Mermaid.kt`: the flowchart and sequence parsers, front matter, the dispatch to the others
  (`Kinds.kt`), with errors by line. `GraphKinds.kt`: the kinds read into a `Flowchart` (state,
  class, ER, requirement, C4, architecture). `ChartKinds.kt`, `PlanKinds.kt`, `BlockKinds.kt`: the
  others, each its own type and layout.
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
