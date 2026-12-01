# RemoteCompose live inspector: the in-app agent

A debug-only Android library that lets tools inspect the RemoteCompose documents a running app
shows: component trees with live bounds, named (host) variables and any variable by id, a
component's modifiers and operations, events; and act on them: set a variable, tap, highlight a
component, screenshot. The client is kobento-mcp's `rc-live` MCP server
(`kobento-mcp/mcp/live-server.mjs`).

## Adding it to an app

```kotlin
// app/build.gradle.kts: debug builds only, never release
debugImplementation(project(":inspector"))   // or the module, copied or published
```

That is all: the library starts itself (a content provider, `RcInspectorInstaller`) and finds the
`RemoteComposePlayer` views in the app's started activities. It brings no player of its own
(`compileOnly`): it works with the one the app uses, through its API and, for the player's
internals (its `RemoteContext`, the named-variable table), reflection. It is built against the
androidx.dev snapshot pinned in `gradle.properties`.

The showcases app (`:app`) includes it in debug builds.

## How tools reach it

The agent listens on a local Unix socket, `localabstract:rc-inspector_<package>`: no network
permission, nothing reachable from outside the device. From the desktop:

```sh
adb forward tcp:0 localabstract:rc-inspector_dev.kobento.showcases   # prints the local port
```

`rc-live` does this itself. Logcat shows `RcInspector: listening on ...` when the agent starts.

## Protocol

JSON lines. A request `{"id": 1, "cmd": "tree", "args": {"player": 0}}` gets
`{"id": 1, "ok": true, "result": ...}` or `{"id": 1, "ok": false, "error": "..."}`. Commands
(`Commands.kt` and `Timed.kt` document each): `hello`, `players`, `tree`, `component`,
`find`, `at`, `variables`, `ids`, `set`, `clear`, `check`, `errors`, `trace`, `load`, `restore`,
`highlight`, `tap`, `accessibility` (what TalkBack is given: nodes, reading order, problems),
`time` (freeze, step or resume the player's clock); and, taking time on the connection's thread, `screenshot` (with `labels`:
component ids drawn on it), `act` (do something, report what changed), `wait` (until
expectations hold), `pick` (the next tap on the device selects a component), `diagnose` (why it
redraws); `subscribe`, `unsubscribe`. After `subscribe`,
the connection also receives events without an id (`Events.kt`): `action`, `idAction`,
`variable`, `document`.

Commands run on the main thread, where the players live. Coordinates are the document's (the
player's pixels from its top left); a screenshot is taken at the screen's resolution (PixelCopy),
host scaling included.

## Security

Debug builds only. Anyone with adb access to the device can read every value the documents and
the host hold, and change the named ones.
