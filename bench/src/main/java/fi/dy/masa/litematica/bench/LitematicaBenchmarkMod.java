package fi.dy.masa.litematica.bench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.data.SchematicHolder;
import fi.dy.masa.litematica.config.Configs;
import fi.dy.masa.litematica.render.LitematicaRenderer;
import fi.dy.masa.litematica.render.IWorldSchematicRenderer;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacementManager;
import fi.dy.masa.litematica.selection.Box;

/** Client-side, repeatable workload driver and per-frame telemetry recorder. */
public final class LitematicaBenchmarkMod implements ClientModInitializer
{
    private static final String PREFIX = "litematica.bench.";
    private static final int SETTLE_FRAMES_REQUIRED = 30;
    private static final int CAMERA_POSES = 4;
    private static final int POSE_WARMUP_TICKS = 20;
    private final AtomicBoolean started = new AtomicBoolean();

    private Path schematicPath;
    private BufferedWriter csv;
    private String scenario;
    private String phase = "waiting_for_world";
    private long runStartedNanos;
    private long previousFrameNanos;
    private long loadStartedNanos;
    private long schematicLoadedNanos;
    private long placementAddedNanos;
    private long firstWorldFrameNanos;
    private long firstVisibleNanos;
    private long settledNanos;
    private long frameNumber;
    private long lastWorldTick;
    private int startupTicks;
    private int settleTimeoutTicks;
    private int poseTicks;
    private int waitingTicks;
    private int ticksWithoutWorld;
    private int settleFrames;
    private int poseIndex;
    private int ticksInPose;
    private int xSize;
    private int ySize;
    private int zSize;
    private int blockCount;
    private int regionCount;
    private double centerX;
    private double centerY;
    private double centerZ;
    private RuntimeSnapshot lastSnapshot = RuntimeSnapshot.EMPTY;
    private boolean settled;
    private boolean failed;
    private boolean poseScreenshotTaken;
    private boolean fallbackWorldOpenStarted;
    private long cachedRssBytes;

    @Override
    public void onInitializeClient()
    {
        this.startupTicks = Math.max(0, Integer.getInteger(PREFIX + "startupTicks", 20));
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);
        WorldRenderEvents.END_MAIN.register(context -> this.onWorldRender(Minecraft.getInstance()));
        Runtime.getRuntime().addShutdownHook(new Thread(this::closeOutput, "litematica-bench-close"));
    }

    private void onClientTick(Minecraft client)
    {
        if (client.level == null || client.player == null)
        {
            this.handleWorldStartup(client);
        }

        if (this.csv == null && !this.failed && client.level != null && client.player != null)
        {
            if (++this.waitingTicks >= this.startupTicks)
            {
                this.startRun(client);
            }
        }

        if (this.csv == null || client.level == null || client.player == null)
        {
            return;
        }

        this.lastWorldTick = client.level.getGameTime();
        if (this.phase.equals("settling"))
        {
            this.applyPose(client.player, 0);
            this.waitingTicks++;
            if (this.isSettled(this.lastSnapshot))
            {
                this.settleFrames++;
                if (this.settleFrames >= SETTLE_FRAMES_REQUIRED)
                {
                    this.settled = true;
                    this.settledNanos = System.nanoTime();
                    this.writeMarker("SETTLED", "settled_ns=" + (this.settledNanos - this.runStartedNanos)
                            + ",visible_renderers=" + this.lastSnapshot.visibleRenderers);
                    this.beginPose(client, 0);
                }
            }
            else
            {
                this.settleFrames = 0;
            }

            if (!this.settled && this.waitingTicks >= this.startupTicks + this.settleTimeoutTicks)
            {
                this.phase = "settle_timeout";
                this.writeMarker("SETTLE_TIMEOUT", "visible=" + this.lastSnapshot.visibleRenderers
                        + ",rendered=" + this.lastSnapshot.renderedChunks
                        + ",dirty=" + this.lastSnapshot.dirtyChunks + ",rebuild=" + this.lastSnapshot.rebuildQueue
                        + ",upload=" + this.lastSnapshot.uploadQueue);
                this.failed = true;
                this.closeOutput();
                this.stopClient(client);
            }
        }
        else if (this.phase.startsWith("pose_"))
        {
            this.applyPose(client.player, this.poseIndex);
            if (this.ticksInPose + 1 == POSE_WARMUP_TICKS)
            {
                this.phase = "pose_" + this.poseIndex;
            }
            if (++this.ticksInPose >= this.poseTicks)
            {
                int nextPose = this.poseIndex + 1;
                if (nextPose >= CAMERA_POSES)
                {
                    this.phase = "complete";
                    this.writeMarker("RUN_COMPLETE", "settled=" + this.settled + ",frames=" + this.frameNumber);
                    this.closeOutput();
                    this.stopClient(client);
                }
                else
                {
                    this.beginPose(client, nextPose);
                }
            }
        }
    }

    private void handleWorldStartup(Minecraft client)
    {
        if (this.csv != null || this.failed)
        {
            return;
        }

        int tick = ++this.ticksWithoutWorld;
        if ((tick % 40) == 1)
        {
            Path save = client.gameDirectory.toPath().resolve("saves").resolve("Benchmark").resolve("level.dat");
            System.out.println("[LitematicaBench] WAITING_FOR_WORLD tick=" + tick
                    + " screen=" + (client.screen == null ? "none" : client.screen.getClass().getName())
                    + " world_property=" + System.getProperty(PREFIX + "world")
                    + " save_exists=" + Files.isRegularFile(save) + " save=" + save);
        }

        if (tick >= 240 && !this.fallbackWorldOpenStarted)
        {
            String worldName = System.getProperty(PREFIX + "world");
            if (worldName == null)
            {
                this.failWorldStartup(client, "litematica.bench.world property is missing");
                return;
            }

            if (client.screen != null)
            {
                Path save = client.gameDirectory.toPath().resolve("saves").resolve(worldName).resolve("level.dat");
                if (Files.isRegularFile(save))
                {
                    this.fallbackWorldOpenStarted = true;
                    System.out.println("[LitematicaBench] QUICKPLAY_FALLBACK_OPEN world=" + worldName
                            + " save=" + save);
                    client.createWorldOpenFlows().openWorld(worldName, () ->
                            System.out.println("[LitematicaBench] QUICKPLAY_FALLBACK_CALLBACK world=" + worldName));
                }
                else
                {
                    this.failWorldStartup(client, "expected save missing: " + save);
                    return;
                }
            }
        }

        if (tick >= 1800)
        {
            this.failWorldStartup(client, "no world after " + tick + " client ticks; fallback="
                    + this.fallbackWorldOpenStarted);
        }
    }

    private void failWorldStartup(Minecraft client, String reason)
    {
        this.failed = true;
        System.err.println("[LitematicaBench] WORLD_START_FAILED " + reason + " screen="
                + (client.screen == null ? "none" : client.screen.getClass().getName()));
        this.stopClient(client);
    }

    private void startRun(Minecraft client)
    {
        if (!this.started.compareAndSet(false, true))
        {
            return;
        }

        try
        {
            this.scenario = System.getProperty(PREFIX + "scenario", "default");
            this.startupTicks = Math.max(0, Integer.getInteger(PREFIX + "startupTicks", 20));
            this.settleTimeoutTicks = Math.max(200, Integer.getInteger(PREFIX + "settleTimeoutTicks", 18_000));
            this.poseTicks = Math.max(POSE_WARMUP_TICKS + 20, Integer.getInteger(PREFIX + "poseTicks", 120));
            String schematicProperty = System.getProperty(PREFIX + "schematic");
            String outputProperty = System.getProperty(PREFIX + "output");
            if (outputProperty == null)
            {
                throw new IllegalArgumentException("litematica.bench.output is required");
            }

            Path outputPath = Path.of(outputProperty).toAbsolutePath().normalize();
            Files.createDirectories(outputPath.getParent());
            this.csv = Files.newBufferedWriter(outputPath, StandardCharsets.UTF_8);
            this.csv.write("frame,scenario,phase,world_tick,elapsed_ns,frame_time_ns,instant_fps,heap_used_bytes,heap_committed_bytes,rss_bytes,player_x,player_y,player_z,yaw,pitch,visible_renderers,rendered_chunks,dirty_chunks,rebuild_queue,upload_queue\n");
            this.csv.flush();
            this.runStartedNanos = System.nanoTime();
            this.loadStartedNanos = this.runStartedNanos;

            if ("empty".equals(this.scenario) && schematicProperty == null)
            {
                this.phase = "empty";
                this.writeMarker("EMPTY_SCENARIO_STARTED", "frames=600");
                return;
            }

            if (schematicProperty == null)
            {
                throw new IllegalArgumentException("litematica.bench.schematic is required unless scenario=empty");
            }

            this.schematicPath = Path.of(schematicProperty).toAbsolutePath().normalize();
            this.phase = "cold_load";
            this.writeMarker("LOAD_STARTED", "path=" + this.schematicPath);

            if ("mismatch-overlay".equals(this.scenario))
            {
                Configs.Visuals.ENABLE_SCHEMATIC_OVERLAY.setBooleanValue(true);
                Configs.Visuals.ENABLE_SCHEMATIC_OVERLAY_CULLING.setBooleanValue(false);
                Configs.Visuals.SCHEMATIC_OVERLAY_TYPE_EXTRA.setBooleanValue(true);
                Configs.Visuals.SCHEMATIC_OVERLAY_ENABLE_SIDES.setBooleanValue(true);
                Configs.Visuals.SCHEMATIC_OVERLAY_RENDER_THROUGH.setBooleanValue(true);
                BlockPos mismatchPos = new BlockPos(64, 80, 64);
                boolean changed = client.level.setBlock(mismatchPos, Blocks.STONE.defaultBlockState(), 3);
                boolean stonePresent = client.level.getBlockState(mismatchPos).is(Blocks.STONE);
                this.writeMarker("CLIENT_ONLY_BLOCK_VERIFIED", "pos=" + mismatchPos.toShortString()
                        + ",set_changed=" + changed + ",stone_present=" + stonePresent);
                if (!stonePresent)
                {
                    throw new IllegalStateException("Could not establish client-only stone at " + mismatchPos);
                }
                this.writeMarker("EXTRA_OVERLAY_CONFIG_VERIFIED", "enabled="
                        + Configs.Visuals.ENABLE_SCHEMATIC_OVERLAY.getBooleanValue()
                        + ",culling=" + Configs.Visuals.ENABLE_SCHEMATIC_OVERLAY_CULLING.getBooleanValue()
                        + ",extra=" + Configs.Visuals.SCHEMATIC_OVERLAY_TYPE_EXTRA.getBooleanValue()
                        + ",sides=" + Configs.Visuals.SCHEMATIC_OVERLAY_ENABLE_SIDES.getBooleanValue()
                        + ",through=" + Configs.Visuals.SCHEMATIC_OVERLAY_RENDER_THROUGH.getBooleanValue());
            }

            LitematicaSchematic schematic = LitematicaSchematic.createFromFile(this.schematicPath.getParent(), this.schematicPath.getFileName().toString());
            if (schematic == null)
            {
                throw new IOException("Litematica rejected schematic " + this.schematicPath);
            }

            this.schematicLoadedNanos = System.nanoTime();
            this.blockCount = schematic.getMetadata().getTotalBlocks();
            this.regionCount = schematic.getMetadata().getRegionCount();
            Vec3i size = schematic.getMetadata().getEnclosingSize();
            this.xSize = size.getX();
            this.ySize = size.getY();
            this.zSize = size.getZ();
            this.calculateSchematicCenter(schematic);
            SchematicHolder.getInstance().addSchematic(schematic, true);

            SchematicPlacement placement = SchematicPlacement.createFor(
                    schematic, new BlockPos(0, 64, 0), schematic.getMetadata().getName(), true, true);
            SchematicPlacementManager manager = DataManager.getSchematicPlacementManager();
            manager.addSchematicPlacement(placement, false);
            manager.setSelectedSchematicPlacement(placement);
            this.placementAddedNanos = System.nanoTime();
            this.phase = "settling";
            this.writeMarker("SCHEMATIC_LOADED", "blocks=" + this.blockCount + ",regions=" + this.regionCount
                    + ",size=" + this.xSize + "x" + this.ySize + "x" + this.zSize
                    + ",parse_ns=" + (this.schematicLoadedNanos - this.loadStartedNanos));
            this.writeMarker("PLACEMENT_ADDED", "placement_ns=" + (this.placementAddedNanos - this.loadStartedNanos));
            System.out.println("[LitematicaBench] loaded workload " + this.scenario + " blocks=" + this.blockCount
                    + " size=" + this.xSize + "x" + this.ySize + "x" + this.zSize);
        }
        catch (Throwable error)
        {
            this.failed = true;
            this.phase = "failed";
            this.writeMarker("RUN_FAILED", error.getClass().getName() + ": " + error.getMessage());
            error.printStackTrace();
            this.closeOutput();
            this.stopClient(client);
        }
    }

    private void onWorldRender(Minecraft client)
    {
        if (this.csv == null || client.level == null || client.player == null)
        {
            return;
        }

        long now = System.nanoTime();
        long frameTime = this.previousFrameNanos == 0L ? 0L : now - this.previousFrameNanos;
        this.previousFrameNanos = now;
        if (this.firstWorldFrameNanos == 0L)
        {
            this.firstWorldFrameNanos = now;
            this.writeMarker("FIRST_WORLD_FRAME", "elapsed_ns=" + (now - this.runStartedNanos));
        }

        this.lastSnapshot = RuntimeSnapshot.capture();
        if (this.firstVisibleNanos == 0L && this.lastSnapshot.renderedChunks > 0)
        {
            this.firstVisibleNanos = now;
            this.writeMarker("FIRST_VISIBLE", "first_visible_ns=" + (now - this.runStartedNanos)
                    + ",rendered_chunks=" + this.lastSnapshot.renderedChunks);
        }
        long heapUsed = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long heapCommitted = Runtime.getRuntime().totalMemory();
        long elapsed = now - this.runStartedNanos;
        LocalPlayer player = client.player;

        try
        {
            if ((this.frameNumber % 30) == 0)
            {
                this.cachedRssBytes = readProcessRssBytes();
            }
            this.csv.write(new StringBuilder(240)
                    .append(this.frameNumber++).append(',').append(csv(this.scenario)).append(',').append(csv(this.phase)).append(',')
                    .append(this.lastWorldTick).append(',').append(elapsed).append(',').append(frameTime).append(',')
                    .append(frameTime > 0L ? 1_000_000_000.0 / frameTime : 0.0).append(',')
                    .append(heapUsed).append(',').append(heapCommitted).append(',').append(this.cachedRssBytes).append(',')
                    .append(player.getX()).append(',').append(player.getY()).append(',').append(player.getZ()).append(',')
                    .append(player.getYRot()).append(',').append(player.getXRot()).append(',')
                    .append(this.lastSnapshot.visibleRenderers).append(',').append(this.lastSnapshot.renderedChunks).append(',')
                    .append(this.lastSnapshot.dirtyChunks).append(',')
                    .append(this.lastSnapshot.rebuildQueue).append(',').append(this.lastSnapshot.uploadQueue).append('\n').toString());
            if ("empty".equals(this.phase) && this.frameNumber >= 600)
            {
                this.phase = "complete";
                this.writeMarker("RUN_COMPLETE", "scenario=empty,frames=" + this.frameNumber);
                this.closeOutput();
                this.stopClient(client);
                return;
            }
            if (this.phase.equals("pose_" + this.poseIndex) && !this.poseScreenshotTaken
                    && this.ticksInPose >= POSE_WARMUP_TICKS + 10)
            {
                this.poseScreenshotTaken = true;
                String screenshot = "litematica-bench-" + safeFileName(this.scenario) + "-pose-" + this.poseIndex;
                Screenshot.grab(client.gameDirectory, screenshot + ".png", client.getMainRenderTarget(), 1, message -> { });
                this.writeMarker("SCREENSHOT_REQUESTED", "name=" + screenshot);
            }
            if ((this.frameNumber % 120) == 0)
            {
                this.csv.flush();
            }
        }
        catch (IOException error)
        {
            this.failed = true;
            error.printStackTrace();
            this.closeOutput();
            this.stopClient(client);
        }
    }

    private boolean isSettled(RuntimeSnapshot snapshot)
    {
        return snapshot.renderedChunks > 0 && snapshot.dirtyChunks == 0
                && snapshot.rebuildQueue == 0 && snapshot.uploadQueue == 0;
    }

    private void beginPose(Minecraft client, int index)
    {
        this.poseIndex = index;
        this.ticksInPose = 0;
        this.phase = "pose_" + index + "_warmup";
        this.poseScreenshotTaken = false;
        this.applyPose(client.player, index);
        this.writeMarker("CAMERA_POSE", "index=" + index + ",x=" + client.player.getX() + ",y="
                + client.player.getY() + ",z=" + client.player.getZ() + ",yaw=" + client.player.getYRot()
                + ",pitch=" + client.player.getXRot());
    }

    private void stopClient(Minecraft client)
    {
        client.execute(client::stop);
    }

    private void calculateSchematicCenter(LitematicaSchematic schematic)
    {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Box box : schematic.getAreas().values())
        {
            BlockPos first = box.getPos1();
            BlockPos second = box.getPos2();
            minX = Math.min(minX, Math.min(first.getX(), second.getX()));
            minY = Math.min(minY, Math.min(first.getY(), second.getY()));
            minZ = Math.min(minZ, Math.min(first.getZ(), second.getZ()));
            maxX = Math.max(maxX, Math.max(first.getX(), second.getX()));
            maxY = Math.max(maxY, Math.max(first.getY(), second.getY()));
            maxZ = Math.max(maxZ, Math.max(first.getZ(), second.getZ()));
        }
        if (minX != Integer.MAX_VALUE)
        {
            this.centerX = (minX + (double) maxX + 1.0) * 0.5;
            this.centerY = (minY + (double) maxY + 1.0) * 0.5;
            this.centerZ = (minZ + (double) maxZ + 1.0) * 0.5;
        }
        else
        {
            this.centerX = this.xSize * 0.5;
            this.centerY = this.ySize * 0.5;
            this.centerZ = this.zSize * 0.5;
        }
    }

    private void applyPose(LocalPlayer player, int index)
    {
        if ("mismatch-overlay".equals(this.scenario))
        {
            // Place the overlay probe near the center of the screenshot at a shallow angle.
            double x = 64.5;
            double y = 80.0;
            double z = 94.0;
            double dx = 64.5 - x;
            double dy = 80.0 - (y + player.getEyeHeight());
            double dz = 64.5 - z;
            float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            player.setPos(x, y, z);
            player.setYRot(yaw);
            player.setXRot(pitch);
            return;
        }

        double radius = Math.max(24.0, Math.min(96.0, Math.max(this.xSize, this.zSize) * 0.8));
        double angle = (Math.PI * 2.0 * index) / CAMERA_POSES;
        double x = this.centerX + Math.cos(angle) * radius;
        double z = this.centerZ + Math.sin(angle) * radius;
        double y = this.centerY + Math.max(12.0, this.ySize * 0.75);
        double dx = this.centerX - x;
        double dy = this.centerY - y - player.getEyeHeight();
        double dz = this.centerZ - z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
        player.setPos(x, y + 64.0, z);
        player.setYRot(yaw);
        player.setXRot(pitch);
    }

    private void writeMarker(String marker, String details)
    {
        System.out.println("[LitematicaBench] " + marker + " scenario=" + this.scenario + " " + details);
    }

    private void closeOutput()
    {
        BufferedWriter writer = this.csv;
        this.csv = null;
        if (writer != null)
        {
            try
            {
                writer.flush();
                writer.close();
            }
            catch (IOException error)
            {
                error.printStackTrace();
            }
        }
    }

    private static long readProcessRssBytes()
    {
        try
        {
            for (String line : Files.readAllLines(Path.of("/proc/self/status")))
            {
                if (line.startsWith("VmRSS:"))
                {
                    String[] pieces = line.trim().split("\\s+");
                    return Long.parseLong(pieces[1]) * 1024L;
                }
            }
        }
        catch (IOException | RuntimeException ignored)
        {
            // The runner may not expose procfs. The CSV uses zero to indicate unavailable RSS.
        }
        return 0L;
    }

    private static String csv(String value)
    {
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    private static String safeFileName(String value)
    {
        return value.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private record RuntimeSnapshot(int visibleRenderers, int renderedChunks, int dirtyChunks, int rebuildQueue, int uploadQueue)
    {
        private static final RuntimeSnapshot EMPTY = new RuntimeSnapshot(0, 0, 0, 0, 0);

        static RuntimeSnapshot capture()
        {
            try
            {
                IWorldSchematicRenderer worldRenderer = LitematicaRenderer.getInstance().getWorldRenderer();
                Object infos = field(worldRenderer, "renderInfos");
                Object dirty = field(worldRenderer, "chunksToUpdate");
                Object dispatcher = field(worldRenderer, "renderDispatcher");
                Method renderedMethod = worldRenderer.getClass().getDeclaredMethod("getRenderedChunks");
                renderedMethod.setAccessible(true);
                int rendered = (int) renderedMethod.invoke(worldRenderer);
                if (dispatcher == null)
                {
                    return new RuntimeSnapshot(size(infos), rendered, size(dirty), 0, 0);
                }
                Object rebuilds = field(dispatcher, "queueChunkUpdates");
                Object uploads = field(dispatcher, "queueChunkUploads");
                int uploadCount;
                synchronized (uploads)
                {
                    uploadCount = size(uploads);
                }
                return new RuntimeSnapshot(size(infos), rendered, size(dirty), size(rebuilds), uploadCount);
            }
            catch (ReflectiveOperationException | RuntimeException error)
            {
                return RuntimeSnapshot.EMPTY;
            }
        }

        private static Object field(Object owner, String name) throws ReflectiveOperationException
        {
            if (owner == null)
            {
                return null;
            }
            Field field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        }

        private static int size(Object value)
        {
            return value instanceof java.util.Collection<?> collection ? collection.size() : 0;
        }
    }
}
