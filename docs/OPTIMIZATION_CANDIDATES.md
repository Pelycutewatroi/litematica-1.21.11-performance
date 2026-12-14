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

## Candidate 2: reuse dynamic overlay uniforms (under evaluation)

The official-client flat 10k JFR attributed about 13 MiB of sampled allocation weight to `WorldRendererSchematic.drawOverlayInternal`. Bytecode inspection of the pinned 1.21.11 `DynamicUniforms.writeTransform` confirmed it copies the model-view matrix, color vector, model offset, and texture matrix for every overlay draw. This candidate reuses a `DynamicUniforms.Transform` and calls `writeTransforms`, which serializes the live values immediately without those four copies. It still allocates the returned one-element `GpuBufferSlice[]`; the A/B decides whether the reduced allocation helps enough to keep.

Candidate branch: `candidate/draw-overlay-scratch`, commit `bc8ede69632ce1b564a90cd9de9d0b07aed3310b`.

Correctness gate: fixed-pose screenshots must match, all workload trials must complete, and no overlay, translation, or color regression may appear. Performance gate: a repeatable improvement of at least 5% in a target metric, without a material regression in P99 frame time or other workloads.

## Candidate 3: atomic uploader lookup (under evaluation)

In the official-client JFR, `ChunkRenderGpuDispatcher.addOrGetUploader` had about 6.1 MiB of sampled `Long` allocation attribution. It boxes the packed chunk key for separate `containsKey`, `put`, and `get` calls. The check-then-put sequence also allows the render thread and a worker to both create an uploader for the same key, with the later `put` replacing the earlier uploader and its GPU buffer cache. The candidate replaces the sequence with `ConcurrentHashMap.computeIfAbsent` so only one uploader is installed for each key and the key is looked up once.

Correctness gate: same uploaded geometry and screenshots, no lost buffers, stable uploader counts across repeated view movement, and no worker/render-thread failures. Performance gate: at least 5% repeatable improvement in a target metric or a demonstrated reduction in allocations without regressions.

These figures are from a pinned GitHub-hosted Linux software renderer. They do not represent Android or Mali GPU performance.
