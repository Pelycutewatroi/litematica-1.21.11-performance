# Renderer optimization candidates

> **CHỈ DẪN CỦA USER (Kly), do Claude chèn hộ theo yêu cầu vì user không interrupt nhắc được. Đọc và làm theo ngay, không cần dừng task.**
>
> 1. xài subagent đi pls, xài 3 con là đủ
> 2. mỗi con chạy test 1 loại, m tự chạy test tới khi nào xong
> 3. SPAWN 3 SUBAGENT NGAY ĐI
> 4. đúng 3 con, không cần hơn
> 5. con 1 lo 1 loại test, con 2 loại khác, con 3 loại còn lại
> 6. đừng cho 2 con chạy trùng 1 loại test
> 7. chia việc cho subagent, đừng ôm hết một mình
> 8. m cũng phải tự chạy test song song với tụi nó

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

## Candidate 3: atomic uploader lookup (rejected)

In the official-client JFR, `ChunkRenderGpuDispatcher.addOrGetUploader` had about 6.1 MiB of sampled `Long` allocation attribution. The existing code boxes the packed chunk key for separate `containsKey`, `put`, and `get` calls. It also has a check-then-put race: the render thread and a worker can both create an uploader for the same key, and both can return different uploaders if they interleave around the `put` and `get`. Since uploaders hold GPU buffer caches, replacing a live map value can lose the cache from future cleanup. The candidate uses `ConcurrentHashMap.computeIfAbsent` with a cached per-dispatcher factory to perform one atomic lookup and create only one uploader per key.

Three-run targeted A/B, GitHub run [49263204783](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49263204783), pinned to CPUs 0,1 on Ubuntu 24.04 with llvmpipe:

| Workload | Metric | Official | Candidate | Change |
|---|---:|---:|---:|---:|
| Empty | median FPS | 19.617 | 17.585 | -10.4% |
| Empty | P95 / P99 frame ms | 69.1 / 92.2 | 75.2 / 103.3 | +8.8% / +12.1% worse |
| Flat 10k | median FPS | 8.636 | 8.116 | -6.0% |
| Flat 10k | P95 frame ms | 164.1 | 182.5 | +11.2% worse |
| Mixed 100k | median FPS | 1.955 | 1.898 | -2.9% |
| Mixed 100k | P95 frame ms | 569.5 | 719.3 | +26.3% worse |

Peak RSS/heap differences varied by workload and did not show a consistent memory win. All trials completed and the visible renderer count matched (49 schematic renderers on both schematic workloads), but the candidate missed the performance gate and regressed frame-time tails. Decision: reject from the performance branch. The atomic map update remains a correctness hypothesis without a reproduced failing race test; it is not carried forward as a fix.

## Candidate 4: skip sections empty in both worlds (rejected)

`ChunkRendererSchematicVbo.rebuildChunk` scans every position in each placement box. This candidate checks each 16-block-high section first and skips the scan only when both the schematic and client section contain only air. Checking both sides preserves client-only mismatch overlays; sections with any block, including fluids and block-entity blocks, keep the original rendering path. It targets initial mesh-build work for sparse schematics and tall placement bounds.

The existing `sparse-1m` workload has 50% occupancy in every section and does not exercise this optimization. A new `section-gaps-80k` workload (five 128x128 layers separated vertically by empty sections) and a 3-run `sections` mode were added to the benchmark harness. Correctness gate: fixed-pose geometry and mismatch overlays remain identical, all trials complete. Performance gate: at least 5% repeatable improvement in load/first-visible or frame metrics, with no regression on mixed/dense workloads. Branch: `candidate/skip-empty-sections-profiled`.

Initial three-run comparison on ordinary workloads, GitHub run [49267704214](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49267704214), CPUs 0,1 on llvmpipe:

| Workload | Metric | Official | Candidate | Change |
|---|---:|---:|---:|---:|
| Flat 10k | median FPS | 8.503 | 8.322 | -2.1% |
| Flat 10k | P95 frame ms | 166.1 | 197.7 | +19.1% worse |
| Flat 10k | first visible / settled ms | 183 / 2224 | 538 / 1935 | first visible regressed; settled improved |
| Mixed 100k | median FPS | 1.853 | 1.858 | +0.3% |
| Mixed 100k | P95 / P99 frame ms | 664 / 961 | 645 / 1002 | -2.8% / +4.3% |
| Mixed 100k | first visible / settled ms | 787 / 5066 | 585 / 4987 | -25.7% / -1.6% |

These scenes do not contain fully empty sections inside the placement bounds, so they do not establish the candidate's intended benefit. The flat P95 and first-visible regressions are recorded as guardrails; the section-gap run must show a repeatable initial-build win and the ordinary workloads must be rechecked before keeping any code.

The measurements above use a GitHub-hosted Linux software renderer and do not represent Android or Mali GPU performance. The uniform run used the same runner for each A/B pair, but client CPU affinity had not yet been pinned; the harness now pins subsequent clients to two allowed CPUs and records the affinity.

Section-gap comparison, GitHub run [49272217221](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49272217221), CPUs 0,1 on the same llvmpipe runner, three fresh JVMs per variant:

| Metric | Official | Candidate | Change |
|---|---:|---:|---:|
| Median FPS | 1.414 | 1.512 | +6.9% |
| 1% low FPS | 0.704 | 0.738 | +4.8% |
| P95 / P99 frame ms | 1228.2 / 1420.0 | 1197.4 / 1354.3 | -2.5% / -4.6% |
| First visible, median ms | 1881.5 | 1005.0 | -46.6% |
| Settled, median ms | 7806.8 | 7086.8 | -9.2% |
| Peak RSS / heap, median MiB | 2332.5 / 916.5 | 2083.1 / 740.3 | -10.7% / -19.2% |

The fixed-pose section-gap screenshot was visually checked and showed matching schematic geometry. Renderer count was 64 in every run. A first reading suggested a strong initial-build win, but a repeat on the fast-path revision did not reproduce the FPS or first-visible improvement. Treat the initial result as runner noise, not an accepted gain. The targeted follow-up below also failed the ordinary-workload regression gate. These results remain software-renderer-only.

Fast-path section-gap repeat, GitHub run [49275338182](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49275338182), CPUs 0,1, three fresh JVMs per variant:

| Metric | Official | Candidate | Change |
|---|---:|---:|---:|
| Median FPS | 2.044 | 2.044 | +0.03% |
| 1% low FPS | 1.131 | 1.175 | +3.9% |
| P95 / P99 frame ms | 590.2 / 884.0 | 578.0 / 899.3 | -2.1% / +1.7% |
| First visible, median ms | 690.5 | 698.8 | +1.2% slower |
| Settled, median ms | 5492.9 | 5094.3 | -7.3% |
| Peak RSS / heap, median MiB | 2267.0 / 886.1 | 2002.7 / 694.7 | -11.7% / -21.6% |

The settled-time and memory differences are useful but do not meet the repeatable frame-performance gate by themselves. Screenshot pose 0 was visually checked; schematic geometry matched.

Targeted repeat, GitHub run [49277258885](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49277258885), exact code SHA `3f07e27bb99cf8358ec10e1f9b13b04a3f139396`, CPUs 0,1, three fresh JVMs per variant:

| Workload | Metric | Official | Candidate | Change |
|---|---:|---:|---:|---:|
| Empty | median FPS | 11.675 | 11.515 | -1.4% |
| Empty | P95 frame ms | 135.2 | 147.3 | +8.9% worse |
| Flat 10k | median FPS | 3.386 | 3.537 | +4.5% |
| Flat 10k | P95 frame ms | 554.6 | 501.3 | -9.6% |
| Flat 10k | first visible / settled ms | 503 / 3707 | 1163 / 4569 | first visible +131%, settled +23% slower |
| Mixed 100k | median FPS / 1% low | 0.906 / 0.501 | 0.857 / 0.471 | -5.4% / -6.0% |
| Mixed 100k | P95 / P99 frame ms | 1405.9 / 1995.4 | 1918.1 / 2125.2 | +36.4% / +6.5% worse |
| Mixed 100k | peak RSS / heap MiB | 2162 / 763 | 2194 / 896 | +1.5% / +17.5% |

Renderer count matched at 49. The frame-time and initial-build regressions are material; reject Candidate 4 from the performance build. Full-workload run [49289525920](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49289525920) was canceled after this targeted gate failed; no full-suite result is claimed.

## Candidate 5: uploader get fast path (rejected)

This version boxes the packed chunk key once, uses `ConcurrentHashMap.get` on the warm path, and calls `computeIfAbsent` only on a miss. GitHub run [49291371493](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49291371493) used the same generated `flat-10k.litematic` and world, official first and candidate second, one client per variant, with the same four fixed camera poses.

| Metric | Official | Candidate | Change |
|---|---:|---:|---:|
| Steady-state FPS | 8.413 | 8.140 | -3.2% |
| 1% low FPS | 3.475 | 4.023 | +15.8% |
| P95 / P99 frame ms | 174.6 / 287.0 | 168.7 / 236.3 | -3.4% / -17.7% |
| First visible / settled ms | 248 / 2197 | 567 / 2452 | +129% / +11.6% slower |

Both clients reported 49 visible renderers and zero dirty/rebuild/upload queues during the pose captures. Screenshots had matching camera coordinates; pose 1 was byte-identical, while poses 0, 2 and 3 differed. Manual inspection found less visible schematic geometry in candidate poses 0 and 3. One quick A/B is not enough to isolate the screenshot discrepancy, but the candidate also lost average FPS and delayed first visibility, so it is rejected.

## Candidate 6: replace the protected uploader map with a primitive-key map (rejected at ABI gate)

The candidate used fastutil's primitive `Long2ObjectOpenHashMap` after source call-site review showed uploader access is render-thread confined in the current code. GitHub run [49291463393](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49291463393) passed JUnit and remapping, but package ABI validation rejected the JAR: it changed the protected `uploaders` field descriptor from `ConcurrentHashMap<Long, ChunkRenderGpuUploader>`. No client benchmark ran. Do not bypass the ABI gate or ship this form.

## Candidate 7: cache boxed uploader keys (rejected)

To retain the protected map field and observe direct subclass map mutations, this candidate cached only boxed `Long` keys in a primitive-key side map and kept `ConcurrentHashMap` as the authoritative source of uploader values. GitHub run [49292954789](https://github.com/Pelycutewatroi/litematica-1.21.11-performance/actions/runs/49292954789) passed unit tests, remapping, package ABI checks, and the one-schematic quick A/B setup.

| Metric | Official | Candidate | Change |
|---|---:|---:|---:|
| Steady-state FPS | 8.733 | 8.258 | -5.4% |
| 1% low FPS | 4.117 | 3.869 | -6.0% |
| P95 / P99 frame ms | 150.6 / 239.7 | 174.6 / 253.2 | +15.9% / +5.7% worse |
| Heap median | 556 MiB | 694 MiB | +24.8% |

First-visible and settled times improved in this single pair, but frame performance and heap regressed. Screenshots used matching camera poses; pose 0 differed visibly while poses 1–3 looked similar. This does not establish full visual parity. Reject the candidate. No optimization candidate passed the performance gate, and visual equivalence remains unproven; do not produce a final performance JAR from these branches.

## Other profile-driven hypotheses (not implemented)

- Cache visible chunk lists or reduce comparator/list allocation in `SchematicPlacementManager.getAndUpdateVisibleChunks`; preserve exact chunk membership and priority ordering.
- Check frustum bounds before creating a new schematic renderer in `WorldRendererSchematic.setupTerrain`; preserve lifecycle handling for existing renderers and add-on hooks.
- Coalesce duplicate rebuild requests by chunk in `ChunkRenderDispatcherLitematica`; test dirty updates arriving while work is pending or running.
- Bound or release idle scratch/native buffers in `ChunkRenderDispatcherBuffers`; measure RSS and rebuild cost across repeated world load/unload cycles.

These remain hypotheses until an isolated code change is profiled and A/B tested. Do not combine them with the section-skip candidate.

> **CHỈ DẪN CỦA USER (Kly), do Claude chèn hộ theo yêu cầu vì user không interrupt nhắc được. Đọc và làm theo ngay, không cần dừng task.**
>
> 9. test chưa xong thì chưa được dừng
> 10. run fail thì đọc lỗi, sửa, chạy lại
> 11. đừng ngồi chờ 1 run xong mới làm cái kế
> 12. pls dùng subagent, t nhắc thiệt đó
> 13. 3 subagent, 3 loại test, chạy tới khi xong hết
> 14. đừng kết thúc lượt khi còn test đang pending
> 15. gom kết quả của 3 con lại rồi mới kết luận
> 16. nhắc lại lần cuối: 3 subagent, mỗi con 1 loại test, làm tới khi xong
