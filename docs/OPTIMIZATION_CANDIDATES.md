# Renderer optimization candidates

## Candidate 1: early exit in overlay culling (rejected)

The official-client JFR sampled `ChunkRendererSchematicVbo.shouldCullOverlayPos` at about 2.4 MiB of estimated allocation attribution in the flat 10k run. An early return preserves the boolean result but did not produce a repeatable performance win.

Three-run targeted A/B on the pinned GitHub software renderer:

| Workload | Metric | Official | Candidate | Change |
|---|---:|---:|---:|---:|
| Empty | mean FPS | 19.143 | 19.149 | +0.0% |
| Empty | P99 frame ms | 100.705 | 102.510 | +1.8% worse |
| Flat 10k | mean FPS | 8.527 | 8.086 | -5.2% |
| Mixed 100k | mean FPS | 1.854 | 1.876 | +1.2% |
| Mixed 100k | 1% low FPS | 1.163 | 1.026 | -11.8% |
| Mixed 100k | P99 frame ms | 860.023 | 975.106 | +13.4% worse |

Decision: reject. The FPS changes do not clear the 5% threshold consistently and tail latency regresses on the mixed schematic. Candidate code remains only on the separate research branch `candidate/overlay-cull`.

## Candidate 2: reuse dynamic overlay uniforms (rejected)

The official-client flat 10k JFR attributed about 13 MiB of sampled allocation weight to `WorldRendererSchematic.drawOverlayInternal`. Bytecode inspection of the pinned 1.21.11 `DynamicUniforms.writeTransform` confirmed it copies the model-view matrix, color vector, model offset, and texture matrix for every overlay draw. This candidate reuses a `DynamicUniforms.Transform` and calls `writeTransforms`, which serializes the live values immediately without those four copies. It still allocates the returned one-element `GpuBufferSlice[]`; the A/B decides whether the reduced allocation helps enough to keep.

Three-run targeted A/B, GitHub run [49257226976](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49257226976), same Ubuntu software-renderer job, but before CPU affinity pinning was added:

| Workload | Metric | Official | Candidate | Change |
|---|---:|---:|---:|---:|
| Empty | median FPS | 17.335 | 17.093 | -1.4% |
| Flat 10k | median FPS | 6.847 | 6.476 | -5.4% |
| Flat 10k | P99 frame ms | 372.828 | 387.634 | +4.0% worse |
| Mixed 100k | median FPS | 1.402 | 1.426 | +1.7% |
| Mixed 100k | 1% low FPS | 0.778 | 0.725 | -6.8% |
| Mixed 100k | P95 / P99 frame ms | 1191 / 1285 | 1085 / 1378 | P95 -8.9%, P99 +7.3% |

Peak RSS medians were noisy and inconsistent: candidate vs official was 1849.7 vs 1695.3 MiB empty, 1694.9 vs 1622.1 MiB flat, and 2062.6 vs 2197.6 MiB mixed. Both variants reached the same Dynamic Transforms UBO capacity of 256 for schematic workloads, so the initial suspicion of a higher final capacity was not borne out. Fixed-pose images retained the same schematic geometry; screenshot differences were in the background/world outside the overlay.

Decision: reject. The candidate regressed flat-workload FPS by more than the 5% gate and worsened the mixed workload's 1% low and P99; the P95 improvement and mixed average FPS gain were inconsistent trade-offs. It is not part of the performance branch.

## Candidate 3: atomic uploader lookup (under evaluation)

In the official-client JFR, `ChunkRenderGpuDispatcher.addOrGetUploader` had about 6.1 MiB of sampled `Long` allocation attribution. The existing code boxes the packed chunk key for separate `containsKey`, `put`, and `get` calls. It also has a check-then-put race: the render thread and a worker can both create an uploader for the same key, and both can return different uploaders if they interleave around the `put` and `get`. Since uploaders hold GPU buffer caches, replacing a live map value can lose the cache from future cleanup. The candidate uses `ConcurrentHashMap.computeIfAbsent` with a cached per-dispatcher factory to perform one atomic lookup and create only one uploader per key.

Correctness gate: all client trials complete, screenshots and renderer counts match, and no upload/worker errors appear. Performance gate: at least 5% repeatable improvement in a target metric or measurable allocation reduction without FPS, tail-latency, or memory regressions. Branch: `candidate/uploader-lookup-pinned`.

## Candidate 4: skip sections empty in both worlds (under evaluation)

`ChunkRendererSchematicVbo.rebuildChunk` scans every position in each placement box. This candidate checks each 16-block-high section first and skips the scan only when both the schematic and client section contain only air. Checking both sides preserves client-only mismatch overlays; sections with any block, including fluids and block-entity blocks, keep the original rendering path. It is intended to reduce initial mesh-build work for sparse schematics and tall placement bounds.

Correctness gate: same fixed-pose geometry, overlays for schematic/client mismatches, fluids, cutout and translucent blocks; all client trials complete. Performance gate: at least 5% repeatable improvement in load/first-visible or frame metrics on sparse workloads, with no regression on mixed/dense workloads. Branch: `candidate/skip-empty-sections`.

The measurements above use a GitHub-hosted Linux software renderer and do not represent Android or Mali GPU performance. The uniform run used the same runner for each A/B pair, but client CPU affinity had not yet been pinned; the harness now pins subsequent clients to two allowed CPUs and records the affinity.
