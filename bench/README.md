# Litematica client benchmark harness

This small client mod drives a pinned Litematica 0.26.17 workload after the
singleplayer world is ready. It loads the `.litematic` through Litematica's
normal file loader, adds one enabled placement at `(0, 64, 0)`, waits for the
visible rebuild and upload queues to remain empty for 30 consecutive frames,
then renders four camera poses around the same schematic bounds.

Pass these JVM properties to the client:

```text
-Dlitematica.bench.output=/absolute/path/measurements/frames.csv
-Dlitematica.bench.schematic=/absolute/path/workloads/scene.litematic
-Dlitematica.bench.scenario=scene-name
-Dlitematica.bench.startupTicks=20
-Dlitematica.bench.settleTimeoutTicks=18000
-Dlitematica.bench.poseTicks=120
```

`scenario=empty` omits the schematic property, records 600 world frames and
exits. This is a secondary client baseline. The client should be started by
the same launcher and world bootstrap for every build under comparison.

The CSV stores every world-render frame with frame duration, instantaneous
FPS, Java heap used and committed, sampled Linux process RSS, player pose,
visible schematic renderer count, pending dirty chunks, and pending rebuild and
upload queues. RSS is sampled every 30 frames and held between samples to keep
procfs reads out of the per-frame hot path. Markers in the client log record
schematic parse time, placement time, first world frame, screenshots,
settle timeout, and successful completion. One PNG is requested per camera
pose under the game's `screenshots` directory.

The render queue state is read reflectively from the pinned 0.26.17 renderer.
If those private field names change, the harness reports zero queue counts,
which must be checked against logs and renderer behavior before using the
settle marker as completion evidence.
