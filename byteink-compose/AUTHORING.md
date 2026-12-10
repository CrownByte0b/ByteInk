# Desktop stroke authoring

Use `com.vivenotes.byteink:byteink-compose` for the drawing surface and
`com.vivenotes.byteink:byteink-kit` for catalog tools and stored rows.
The real Ink engine and packaged native loader arrive transitively. The consuming application
supplies Compose Desktop's platform runtime and enables JVM native access.

## Native capture and immediate Skia authoring

The `byteink-compose` artifact includes real native capture on Windows x86_64 (`WM_POINTER`) and
Linux x86_64 (XInput2 for X11/XWayland, tablet-v2 for native Wayland on JBR). It uses the existing
pinned Ink engine and native libraries. No additional native binary or Java dependency is required. Launch Java 25+ with
`--enable-native-access=ALL-UNNAMED`, as required for Ink/Skiko and the FFM capture adapters.

Use the dedicated surface for authoring without a Compose frame-clock wait:

```kotlin
val finished = remember { mutableStateListOf<Stroke>() }
val renderer = remember { InkMeshRenderer() }
DisposableEffect(renderer) { onDispose { renderer.close() } }

InkLowLatencySurface(
    brush = selectedBrush,
    modifier = Modifier.fillMaxSize(),
    strokeToView = pageToAwtLogical,
    renderer = renderer,
    onStrokeFinished = { pointerId, stroke -> finished.add(stroke) },
    drawContent = { canvas, _, _ ->
        finished.forEach { renderer.render(canvas, it, pageToAwtLogical) }
    },
)
```

Add the completed stroke to the finished scene synchronously in the callback to preserve the
handoff before the next draw. For large pages, supply the existing scene/raster cache through
`drawContent` instead of traversing every stroke. The surface owns its authoring session and
native subscription; a supplied renderer is borrowed. It closes only its own default renderer on
disposal. `InkLowLatencyPanel` provides the same surface directly to Swing hosts. Direct surfaces
use AWT component-local logical coordinates and apply device scaling themselves; do not multiply
`pageToAwtLogical` by Compose's pixel density. See the [wiki's compiling native host example](../docs/guides/authoring.md#native-low-latency-surfaces), including JBR Wayland's SwingGraphics host.

Native packets retain chronological real history and measured pressure. Projected pen tilt is
converted into the Ink polar tilt and shaft azimuth; Windows barrel twist is not shaft orientation.
Native pixels are converted to local coordinates using the current content scale. Each down freezes
its brush, optional-axis availability, page transform and completion callback. Orientation maps
through the inverse transform. Missing axes stay absent, or hold the last real value if the gesture
started with that axis. Physical length is populated only when the host supplies calibrated
`centimetersPerNativePixel`; logical DPI does not establish physical size. A scalar physical length
is omitted under anisotropic scaling or shear.

Each pointer has an independent real Ink engine and predictor. The default forecast holds measured
axes, caps its horizon at 24 ms and displacement at 32 input-coordinate units, and resets on reversals, pauses
and tool changes. The session targets 12 ms ahead. Replacements and new real observations retract
the old speculative tail. A stopped-device forecast expires through the surface's timer. Finish
always removes prediction and reconstructs the canonical stroke from real inputs before encoding.
`InkAuthoringSession(predictorFactory = null)` disables forecasts; custom predictor factories and
native sources can supply other models. `InkInputEvent.Batch` carries chronological real inputs and
a replacement forecast; `Predict` can replace the forecast separately.

For a Compose canvas managed by the host, `InkDrawingSurface` remains available. Its single-controller
overloads choose the first active pointer and safely ignore other pointers until completion. They
accept native history, angles and prediction through `inputSource`; their geometry updates follow
the Compose frame clock. `InkAuthoringSession` supports simultaneous pointers and can also be driven
directly by a host render loop. Use `advanceNow` and `needsAnimationTick` for timed behavior and
forecast expiry, or `advance` with an explicit event-clock timestamp.

`NativeInkInputSource(component, windowHandle, ...)` attaches to a live drawing-area HWND/XID after
`addNotify`. Subscribe and close on AWT EDT; event delivery is serialized there. Linux capture owns
its X connection and follows dynamically created Skia child windows. Windows capture reads history
on the native message thread before it expires, then queues owned observations to EDT. Promoted
pen/touch mouse input is excluded. Disabling/removing the surface, loss of focus, capture loss and
device changes cancel affected gestures. Closing a subscription prevents queued or retained late
callbacks. The source does not intercept input from other application windows.
XInput2 touch selection is exclusive per window; where the toolkit already owns it, the adapter
preserves pen/mouse selection and captures touch on drawing child windows where selection is available.

For native Wayland, use JBR 25 with its Wayland toolkit and launch with:

```text
-Dawt.toolkit.name=WLToolkit
--add-opens=java.desktop/sun.awt.wl=ALL-UNNAMED
--enable-native-access=ALL-UNNAMED
```

The built-in source reports `LINUX_WAYLAND_TABLET` and binds tablet-v2 and `wl_touch` on a private
event queue of JBR's existing display connection. It borrows the connection and window surface;
closing an adapter releases only its own proxies, queue, reader and callbacks. The compositor must
advertise tablet-v2 for pen capture. Primary mouse input comes from AWT without synthetic pressure.
Tablet frames preserve measured pressure and projected tilt; barrel rotation stays separate from
shaft azimuth. Multiple tools and touch contacts have independent lifetimes. Pad buttons, rings
and strips are accepted by the protocol binding but do not select brushes or author strokes.

Binding tablet-v2 takes the pen from the toolkit for every surface of the connection: the
compositor stops moving the mouse pointer for it, and shows no cursor for a tool over a client
surface until that client sets one (Mutter draws none; KWin falls back to a crosshair). Each
source therefore answers every `proximity_in` with the AWT cursor of the component under the tool,
the cursor a mouse would show there, and updates it as hover reports new positions: cursor-shape-v1
`get_tablet_tool_v2`/`set_shape` where the compositor offers it, otherwise `set_cursor` with a
themed surface of the tool's own (libwayland-cursor, `XCURSOR_THEME`/`XCURSOR_SIZE`, the window's
integer scale). AWT's predefined cursors map as JBR maps them for its pointer; a custom cursor named
after a CSS cursor keyword takes that shape, `none` hides the tool's cursor, and anything else shows
the arrow. Tools over a window that no source serves get the arrow. `-Dbyteink.wayland.cursorShape=false`
forces cursor surfaces. Hover reaches `NativeInkInputSource.onHover` on EDT, never the authoring
listener: `Move` carries position, tool, time and tilt without pressure; `Exit` follows proximity
loss, leaving the component or removal. A contact ends hover without `Exit`. Hosts can forward hover
to their UI as mouse motion, as X11 and Windows do for a pen, so cursors and hover states follow it.

Wayland coordinates are surface-local units, mapped on EDT through the current JBR peer scale and
the component's offset. Down outside the drawing component is ignored; an accepted stroke keeps
its captured pointer when it moves outside. For a directly constructed `NativeInkInputSource`,
pass the live top-level `wl_surface`, after JBR configures the visible window, as `windowHandle`.
Hiding and showing a window replaces that surface: recreate a direct source. The built-in panel
waits for configuration and automatically reconnects. It also cancels on proximity loss, device
removal, focus loss and disable/disposal. Hosts using another Wayland runtime can supply their own
`InkInputSource`.

Wayland subscription starts discovery on its reader thread and returns without waiting for the
compositor. Read `NativeInkInputSource.isReady` on EDT, or `InkLowLatencyPanel.isInputReady` for the
built-in panel. Readiness becomes true on EDT after registry discovery and the device-binding sync
reply. It describes an initialized subscription, not the presence of a physical tablet; AWT mouse
can work without tablet-v2. Pen, touch and mouse contacts beginning before readiness are ignored,
including their subsequent moves/releases. Windows/X11 remain ready when subscription returns;
caller-supplied panel sources are assumed ready when their `subscribe` returns.

Closing a Wayland subscription immediately clears readiness, invalidates its delivery generation
and drops queued callbacks. It signals the reader without joining it on EDT; that reader releases
its own proxies, queue and callbacks, including when stopped during discovery. A replacement can
subscribe while that cleanup finishes. A discovery/connection error is delivered on EDT through
`onFailure`, after cancelling gestures and closing that subscription. A late readiness or failure
from a closed subscription cannot affect its replacement.

The dedicated layer coalesces packet bursts into one direct Skia recording/presentation request,
uses double buffering and disables vsync throttling on Windows/X11. Native Wayland uses Skiko's
`SkiaSwingLayer` with software rasterization and immediate EDT painting, because the pinned
heavyweight `SkiaLayer` requires X11 on Linux. Both paths use the same mesh renderer, authoring
session and predictions. This removes the Compose frame-clock wait;
the desktop compositor still controls scanout. It does not implement Android's front-buffer API
or establish physical input-to-display latency. `lastInputToRenderNanos` measures software handler
to Skia recording only. Skia's heavyweight Swing integration also has the usual SwingPanel z-order
and clipping constraints; use the regular canvas surface when those constraints matter.

Opt in to bounded software timings with `panel.latencyDiagnostics = InkLatencyDiagnostics()`
on EDT, or the Compose surface's `latencyDiagnostics` parameter. Snapshot on EDT and serialize
the immutable result off-thread using `snapshot.toJson()`. Records cover native queue wait,
normalization, handling, engine advances, drawing and immediate request return; Wayland also
measures Skiko transfer/Java2D drawing together. Custom sources leave unknown queue timing null.
The [software diagnostics guide](../docs/guides/software-latency.md) explains the boundaries,
capacity/overwrites and tablet-free synthetic verification. Deferred presentation completion
and physical pen-to-photon remain unmeasured.

Native Wayland retains finished content and a composed frame in physical sRGB rasters. Triangle
mesh paints restore the engine's damaged area from the finished background and redraw intersecting
wet strokes in order. Filled outlines (`InkPathRenderer` and mesh-renderer DISCARD coats such as
highlighters) restore their entire old/current wet extent when geometry changes. Dirty regions
also expand across intersecting outlined strokes, including overlaps, because path antialiasing
can change prefix coverage outside native damage or through a partial clip. Prediction removal
and cancellation include the old visible bounds; the
completion callback refreshes finished content before handoff. Incidental OS repaint requests
present the existing frame. Keep `drawContent` stable between changes: call `panel.requestInkRender()`
after changing a scene, erasure/exclusion, view, texture or animation outside completion. This call
invalidates finished content even when the callback object stays the same. The Compose wrapper
does this during its panel update. Changing the callback or clear color also invalidates retention.

The panel's `retainedPixelBudgetBytes` defaults to 64 MiB for both N32 rasters together
(8 × physical width × physical height bytes). Set it to zero to use full redraw; oversized views
and custom renderers also use full redraw. Retention supports the built-in mesh/path renderers and
is released on detach, disable and close. Explicit or queued paints of hidden/disabled panels draw
finished content without retaining pixels; reenabling/showing restores the configured budget.
`retainedPixelBytes`, `retainedBackgroundBuildCount`,
`retainedFullRedrawCount`, `retainedDirtyRedrawCount` and `retainedLastRedrawnPixelCount` expose
retention and raster work; Skiko's full-window pixel transfers and compositor work are separate.
The panel owns its session's updated-region accumulator: borrowed live engines must not be mutated
or have `resetUpdatedRegion()` called by another consumer.

The mesh renderer also retains verified unchanged wet vertices, sixteen-triangle chunks and
texture-free chunk shaders between paints. It compares complete owned snapshots, including all
referenced attributes and indices, independently of the native damage accumulator. Changed
predictions, transforms, colors, atlas frames and partition layouts rebuild affected preparation;
completion/cancellation releases it. Full snapshot export and Skiko's full-window presentation
copies remain. See [RENDERING.md](RENDERING.md) for cache accounting and renderer ownership.

The [Step 3 investigation](../PERFORMANCE_WAYLAND_GPU.md) adds an isolated test-only
EGL/Skia renderer with full Swing readback. It owns its offscreen context; JBR keeps
ownership of the Wayland window. The shipped panel continues to use retained software
rasterization. Requesting Skiko `OPENGL` selects the pinned Linux GLX path, which requires X11.

JBR's optional startup flag `-Dsun.java2d.vulkan=true` can select a Vulkan Java2D
destination for Swing. Check the visible window's `graphicsConfiguration.javaClass.name`:
`WLVKGraphicsConfig` identifies Vulkan, while `WLSMGraphicsConfig` identifies shared memory,
including fallback after unavailable Vulkan initialization. A Vulkan implementation may
run on a CPU. This flag does not change the panel's software Skia rasterizer or prove
display latency; client paint/submission request measurements and fidelity limits are in the report.

Keep Swing's default ancestor buffering for the normal immediate Wayland paint path:
the buffered `paintImmediately` path also asks JBR to commit the owning window.
A custom host that disables Swing buffering globally needs its own supported toolkit
commit arrangement; `Toolkit.sync()` alone flushes the connection without committing
an unbuffered paint. The benchmark's explicit internal peer call is confined to tests.

Verification:

```sh
./gradlew :byteink-compose:test
LIBGL_ALWAYS_SOFTWARE=1 xvfb-run -a ./gradlew :byteink-compose:desktopPenTest
# Native Wayland: install Weston, matching libweston development headers, wayland-scanner,
# a C compiler, pkg-config and Python 3. The script creates and stops a private headless compositor.
bash byteink-compose/src/test/wayland/run.sh -PbyteinkTestJavaHome=/absolute/path/to/jbr25
# Repeat at 2x compositor scaling:
BYTEINK_WAYLAND_TEST_SCALE=2 bash byteink-compose/src/test/wayland/run.sh -PbyteinkTestJavaHome=/absolute/path/to/jbr25
# Actual Java2D destination, native buffer alpha and window lifecycle:
BYTEINK_WAYLAND_TEST_SUITE=presentation BYTEINK_WAYLAND_TEST_VULKAN=true \
    bash byteink-compose/src/test/wayland/run.sh -PbyteinkTestJavaHome=/absolute/path/to/jbr25
# Offscreen EGL mesh diagnostics; no Wayland window or X server is borrowed:
bash byteink-compose/src/test/wayland/run-egl.sh -PbyteinkTestJavaHome=/absolute/path/to/jbr25
# Windows desktop:
./gradlew.bat :byteink-compose:desktopPenTest --no-daemon
```

The native-window suite injects XTEST/Win32 mouse input, checks capture cancellation/resubscription,
and exercises direct mesh rendering, burst coalescing and canonical finished-scene handoff. Its
Windows-only case uses the OS synthetic pen API to verify actual WM_POINTER pressure and tilt
retrieval. The Wayland suite uses C-generated protocol metadata to send real tablet-v2/touch wire
events to JBR windows, verifies pressure, tilt, history, prediction removal, pad child bindings,
simultaneous contacts, bounds filtering, device removal, hide/show, independent windows, repeated
hotplug during detach, visible wet/dry pixels and immediate Skia handoff. Real `wl_pointer` mouse events are delivered
through JBR and AWT. The fixture records each tool's cursor requests: shapes and surfaces carry the
current `proximity_in` serial, follow the AWT cursor under the tool (including a change with no tablet
event after it), are sent again after each proximity, size the themed surface for the window's scale,
and give a window no source serves the arrow; hover reaches `onHover` alone and ends on proximity loss.
These tests do not replace a physical tablet and display-latency measurement.

The separate presentation suite checks the actual SHM/Vulkan surface and buffer at both
scales, finished handoff, resize, hide/show and disable/cleanup. Request Vulkan, force an
unavailable Vulkan ICD, and set `BYTEINK_WAYLAND_TEST_BACKEND=shm` to verify fallback.
Setting the expected backend alone does not disable an available driver. Explicit EGL vendor and Vulkan
ICD files are needed to force a driver on hosts with multiple implementations;
`LIBGL_ALWAYS_SOFTWARE=1` alone does not disable NVIDIA's EGL vendor. The EGL diagnostics
retain a separate strict promotion check (`BYTEINK_EGL_TEST_PROMOTION_CHECK=true`), which
currently rejects a sparse CPU/GPU reference difference; a passing diagnostic is not promotion.

The vendored tablet-v2 and cursor-shape-v1 XML retain their MIT licenses and are pinned by SHA-256
in `WaylandProtocol` and `src/test/wayland/generate.py`. To update one, review upstream protocol changes,
update both pins, run the generator and repeat the native suite. `generate.py --check` rejects stale
Java metadata; the test server is generated independently by `wayland-scanner` from the same XML.

Run the Windows suite in a logged-in desktop session. Windows denies OS pen injection from
SSH/service session 0; use `--no-daemon` so the test worker inherits the interactive session.

API references: [Windows pen history](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-getpointerpeninfohistory),
[pen axes](https://learn.microsoft.com/en-us/windows/win32/api/winuser/ns-winuser-pointer_pen_info),
[XInput2 protocol](https://www.x.org/releases/current/doc/inputproto/XI2proto.txt),
[pinned SkiaLayer](https://github.com/JetBrains/skiko/blob/v0.150.1/skiko/src/awtMain/kotlin/org/jetbrains/skiko/SkiaLayer.awt.kt),
[tablet-v2 protocol](https://gitlab.freedesktop.org/wayland/wayland-protocols/-/blob/main/stable/tablet/tablet-v2.xml),
[Wayland queue ownership and reading](https://wayland.freedesktop.org/docs/html/apb.html),
[JBR Wayland display](https://github.com/JetBrains/JetBrainsRuntime/blob/jbr25/src/java.desktop/unix/classes/sun/awt/wl/WLDisplay.java).

## Compose canvas authoring

```kotlin
@Composable
fun DrawingPage(pageId: String, save: (StoredInkStroke) -> Unit) {
    val controller = rememberInkAuthoringController()
    val renderer = remember { InkPathRenderer() }
    val completed = remember(pageId) { mutableStateListOf<AuthoredViveStroke>() }
    val tool = remember { ViveInkTool(stabilization = 2, sizeDp = 4f) }
    // Page coordinates are dp; this transform maps them to local canvas pixels.
    val density = LocalDensity.current.density
    val pageToView = ImmutableAffineTransform(density, 0f, 0f, 0f, density, 0f)
    key(pageId) {
        InkDrawingSurface(
            controller = controller,
            brush = tool.brush,
            modifier = Modifier.fillMaxSize().background(Color.White),
            strokeToView = pageToView,
            renderer = renderer,
            onStrokeFinished = { stroke ->
                val authored = tool.complete(
                    stroke, UUID.randomUUID().toString(), pageId,
                    completed.size, System.currentTimeMillis(),
                )
                completed += authored
                save(authored.row)
            },
        ) {
            completed.forEach { drawInk(renderer, it.stroke, pageToView) }
        }
    }
}
```

The caller allocates sequence numbers from its own database when writing to an existing page.
The example uses list size only for a new page. Saving may enqueue work on the application's
repository; the callback runs on the UI thread. Existing stored rows are not rewritten.

Create a highlighter tool with
`ViveInkTool(ViveBrushes.HIGHLIGHTER, colorArgb = 0x80ffe000.toInt(), sizeDp = 18f)`.
Highlighters use DISCARD self overlap, store stabilization 0 and never follow theme colour.
Calligraphy ids come from `ViveBrushes.calligraphy(0..5)`; stabilization levels are 0..6, where 6 is a 5 ms window, lighter than 1 (`ViveBrushes.STABILIZATION_STEPS` gives the light-to-heavy order).
`ViveInkTool.complete` rejects a stroke drawn with another tool's brush, preventing inconsistent
brush metadata in stored rows. Size and input coordinates are in the same page units.

The drawing surface captures its brush, transform and completion callback at pointer down.
Changing a tool midway affects the next gesture. Add completed strokes to drawing state in the
callback to replace the live stroke in the same UI update. Disabling or removing the surface
cancels the current gesture. `controller.cancel()` also discards it without invoking completion.
Only one drawing surface may use a controller at a time; `close()` releases its native references
and prevents reuse, while `cancel()` permits another gesture.

Compose mouse and touch input omit pressure rather than storing the default synthetic value.
Stylus input uses reported pressure. Historical observations preserve coordinates and event
timestamps; since Compose history has no pressure field, they retain the last measured pressure.
`InkInputSource.subscribe` accepts native pen input in place of Compose pointer input. Deliver
events on the UI thread and release device listeners when the subscription closes. The first
sample freezes tool type and optional-axis availability. The controller accepts tilt, orientation
and replaceable prediction batches; this canvas does not generate a forecast automatically.

Ink shape updates are scheduled only when pending inputs or timed behaviors require a frame.
Completion calls `finishInput` and then rebuilds the immutable stroke from its real inputs through
Ink's stored-stroke constructor. At the pinned release an incremental mesh can freeze slightly
different derivative-dependent vertices, so this boundary establishes the geometry used on reload.
Input storage also quantizes values; exactness checks use representable samples and explicit
geometry/pixel metrics where quantization matters. The uniform path renderer retains its documented
limits for per-vertex opacity, prediction fading, textures and ACCUMULATE paints.

The headless straight-marker case measures live-to-immutable vertex packing at 0.012878418 page
units (within the 0.25 Ink geometry epsilon), affecting seven antialiased pixels by at most 2/255.
Its finished stroke and decoded stored row have identical outlines and raster pixels. The tests
keep these two boundaries separate, so storage changes cannot hide behind a live-render tolerance.

A settled pressure-pen V1 case (stabilization 1, mouse, size 10) measures 0.28609192 page units
between incremental and one-shot outline vertices and segments. Mesh epsilon is a simplification
tolerance, not a bound on that modeling difference. `pressure-pen-fidelity.json` records the exact
inputs and update sequence; completion returns the canonical reconstruction rather than that
incremental mesh. The 240 family/stabilization/tool reconstruction cases retain strict shape checks.

For large finished pages, construct an `InkScene` from `InkSceneStroke` values once per page state.
Scene transforms and the spatial index are reusable across pan and zoom; the renderer retains a
bounded path cache. Scene entries keep projection transforms, colour overrides and drawing order.
Use `val pageRaster = rememberInkSceneRasterCache()` and
`drawCachedInkScene(pageRaster, scene, renderer, pageToView)` in the drawing block to retain one
transparent viewport image beneath the live stroke. It rebuilds when the scene, view transform or
pixel dimensions change, then composites the image without walking strokes on subsequent frames.
The Compose helper closes it on removal; a directly constructed `InkSceneRasterCache` must be
closed by its owner. Its retained pixel storage is bounded by viewport width × height × 4 bytes.
Keep new strokes in a small separately cached scene to avoid rebuilding the whole page after
each gesture. Call `renderer.clearCache()` when releasing a page.

Full-page Fit can expose every shape at once. Raw rendering of the synthetic 40k page takes about
300 ms on the measured Linux machine and exceeds the default 2,048-shape path cache. The viewport
image removes that repeated cost while drawing in a fixed view; the initial render and changed
pan/zoom views still pay the visible-stroke rendering cost. This is a measured limitation, and the
benchmark records raw Fit, cache generation and cached composition separately.

At 512 × 512 pixels, the measured Linux synthetic 40k page takes 0.083 ms P95 to composite and
0.131 ms P95 for controller input, cached page composition and live-stroke rasterization together.
The cache retains 1 MiB and performs zero background path or raster rebuilds during those live
frames. Initial generation takes 255 ms and changed views about 249 ms. Windows JBR 25 under Wine
measures 0.136 ms P95 for the same live workload; this does not establish Microsoft Windows VM
acceptance. These timings exclude physical input delivery and display latency.

The viewport cache preserves pixels exactly on transparent destinations in the measured three-view
fidelity case. Compositing that layer over opaque backgrounds changes colour channels by at most
1/255, and over a translucent background by at most 2/255, due to premultiplied 8-bit rounding.
`raster-cache-fidelity.json` records all twelve comparisons without changing the renderer tolerance.

## Validation and sample

`./gradlew :samples:viewer:run` opens a blank drawing page. Pen, Calligraphy, Highlighter and
Pan controls also work on an opened notebook. Drawings in this sample are unsaved previews; the
completion callback receives their Android-compatible rows. Notebook save/import validation is
a separate workflow.

`./gradlew build` includes headless Desktop pointer/raster tests and
`:byteink-testing:performanceCheck`. The latter loads 40,000 independently decoded synthetic
strokes, verifies spatial culling and bounded/reused caches, measures raw and cached full-page Fit
and live sample-to-raster CPU times, and checks repeated authoring native-peer cleanup. Reports are written to
`byteink-testing/build/reports/performance/`; headless UI frame timings are in
`byteink-compose/build/reports/performance/interaction.json`.

Use `-PbyteinkPerformanceNotebook=/absolute/path/notebook.vive` for an optional private notebook
measurement. It separately reports the largest real page and a virtual scene of the notebook's
pages; notebook contents and derived artifacts remain outside version control. Timing ceilings
detect gross regressions across CI machines. Headless raster timing measures scheduling and CPU
rendering, not hardware input delivery or physical display latency.

Optional SIMD and bounded-worker preparation are isolated benchmark experiments.
The [CPU preparation report](../docs/guides/cpu-preparation.md) records crossover,
CPU/allocation, exact output and complete-paint controls. No candidate meets its
promotion gates; applications retain scalar preparation without additional JVM flags.

The implementation follows the pinned sources and the
[Ink InProgressStroke lifecycle](https://developer.android.com/reference/androidx/ink/strokes/InProgressStroke).
