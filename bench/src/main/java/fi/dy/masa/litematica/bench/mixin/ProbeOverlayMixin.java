package fi.dy.masa.litematica.bench.mixin;

import java.util.EnumSet;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

import fi.dy.masa.litematica.render.schematic.ChunkMeshDataSchematic;
import fi.dy.masa.litematica.render.schematic.ChunkRenderDataSchematic;
import fi.dy.masa.litematica.render.schematic.ChunkRenderDispatcherBuffers;
import fi.dy.masa.litematica.render.schematic.ChunkRendererSchematicVbo;
import fi.dy.masa.litematica.render.schematic.OverlayRenderType;
import fi.dy.masa.litematica.util.OverlayType;

@Mixin(value = ChunkRendererSchematicVbo.class, remap = false)
public abstract class ProbeOverlayMixin
{
    @Shadow public abstract EnumSet<OverlayRenderType> getOverlayTypes();

    @Inject(method = "renderOverlay", at = @At("RETURN"), remap = false)
    private void litematicaBench$markProbeOverlay(OverlayType type, BlockPos pos, BlockState stateSchematic,
            boolean missing, ChunkRenderDataSchematic data, ChunkMeshDataSchematic chunkMeshData,
            ChunkRenderDispatcherBuffers pack, CallbackInfo ci)
    {
        if (pos.getX() == 64 && pos.getY() == 80 && pos.getZ() == 64)
        {
            System.out.println("[LitematicaBench] PROBE_OVERLAY_RENDERED pos=64,80,64,type=" + type
                    + ",quad_buffer=" + this.getOverlayTypes().contains(OverlayRenderType.QUAD));
        }
    }
}
