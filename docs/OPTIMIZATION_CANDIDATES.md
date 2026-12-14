# Renderer optimization candidates

## Measured candidate

The smoke profile on the pinned Linux software renderer samples `ChunkRendererSchematicVbo.rebuildChunk`, `renderBlocksAndOverlay`, and `renderOverlay` most often in the Litematica stack. The first code candidate changes `shouldCullOverlayPos` to stop checking adjacent faces as soon as one visible face is found. This preserves the previous boolean result while removing unnecessary checks.

The repeated targeted comparison on the same runner completed three fresh JVMs per variant for empty, flat 10k, and mixed 100k workloads. In flat 10k, the candidate median FPS was 8.086 versus 8.527 official, 1% low was 3.604 versus 3.661, p95 was 175.108 ms versus 177.319 ms, and p99 was 266.797 ms versus 261.049 ms. In mixed 100k, median FPS was 1.876 versus 1.854, 1% low was 1.026 versus 1.163, p95 was 697.326 ms versus 692.703 ms, and p99 was 975.106 ms versus 860.023 ms. The empty-scene FPS medians were effectively equal at 19.149 and 19.143. Renderer counts remained 49 in the flat workload. Fixed-pose images showed matching geometry, with one pose byte-identical per schematic. The mixed workload's tail latency regressed, and gains were inconsistent, so this candidate is rejected.

## Candidates not implemented yet

| Candidate | Likely cost | Correctness gate |
| --- | --- | --- |
| Reuse or reduce allocations when collecting visible schematic chunks in `SchematicPlacementManager.getAndUpdateVisibleChunks` | Sorting and collection allocation when placements or camera chunk change | Same visible chunk set and order during camera movement, layer changes, and placement edits |
| Avoid creating renderer state for chunks outside the frustum in `WorldRendererSchematic.setupTerrain` | Renderer bookkeeping for invisible chunks | Same renderer lifecycle for existing chunks, matching images when entering and leaving the frustum, and add-on compatibility |
| Coalesce duplicate chunk rebuild requests through `scheduleChunkRenders` and `ChunkRenderDispatcherLitematica` | Repeated rebuild queue entries after bursts of edits | No lost dirty update while a task is running, including unload and layer changes |
| Skip sections proven empty during `ChunkRendererSchematicVbo.rebuildChunk` | Block scans and mesh work on empty sections | Matching overlay and block geometry for schematic/client mismatch, fluids, translucent blocks, and region boundaries |
| Reduce idle scratch buffer retention in `ChunkRenderDispatcherBuffers` | Native memory held between rebuilds | Lower steady and peak PSS without slower rebuilds or unsafe upload/disposal races |

The remaining items are hypotheses. Run them as separate changes only after repeated profiles identify their call paths as material costs. Reject an item if its image, renderer lifecycle, add-on, or frame-time gate fails.
