package fi.dy.masa.litematica.render.schematic;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import net.minecraft.world.level.ChunkPos;

import fi.dy.masa.litematica.Litematica;
import fi.dy.masa.litematica.Reference;
import fi.dy.masa.litematica.render.IWorldSchematicRenderer;
import fi.dy.masa.litematica.world.WorldSchematic;

public class ChunkRenderGpuDispatcher
{
	protected final ConcurrentHashMap<Long, ChunkRenderGpuUploader> uploaders;
	protected final WorldSchematic world;
	protected final IWorldSchematicRenderer renderer;
	private final Function<Long, ChunkRenderGpuUploader> uploaderFactory = this::createUploader;

	protected ChunkRenderGpuDispatcher(WorldSchematic world, IWorldSchematicRenderer renderer)
	{
		this.uploaders = new ConcurrentHashMap<>(1024, 0.9f, 2);
		this.world = world;
		this.renderer = renderer;
	}

	protected int size()
	{
		return this.uploaders.size();
	}

	protected ChunkRenderGpuUploader addOrGetUploader(final int cx, final int cz)
	{
		final long index = ChunkPos.asLong(cx, cz);

		try
		{
			return getOrCreateUploader(this.uploaders, index, this.uploaderFactory);
		}
		catch (Exception e)
		{
			if (Reference.DEBUG_MODE)
			{
				Litematica.debugLog("addOrGetUploader: Exception obtaining a Chunk Uploader; {}", e.getLocalizedMessage());
			}
		}

		return null;
	}

	static <V> V getOrCreateUploader(ConcurrentHashMap<Long, V> uploaders, Long index, Function<Long, V> factory)
	{
		V existing = uploaders.get(index);

		return existing != null ? existing : uploaders.computeIfAbsent(index, factory);
	}

	private ChunkRenderGpuUploader createUploader(long index)
	{
		ChunkRenderGpuUploader uploader = new ChunkRenderGpuUploader(this.world, this.renderer);
		uploader.setPosition(ChunkPos.getX(index) << 4, this.world.getMinY(), ChunkPos.getZ(index) << 4);

		return uploader;
	}

	protected void removeUploader(final int cx, final int cz)
	{
		final long index = ChunkPos.asLong(cx, cz);

		try
		{
			ChunkRenderGpuUploader oldUploader = this.uploaders.remove(index);

			if (oldUploader != null)
			{
				oldUploader.clear();
			}
		}
		catch (Exception e)
		{
			if (Reference.DEBUG_MODE)
			{
				Litematica.debugLog("removeUploader: Exception removing a Chunk Uploader; {}", e.getLocalizedMessage());
			}
		}
	}

	protected void destroy()
	{
		for (ChunkRenderGpuUploader uploader : this.uploaders.values())
		{
			if (uploader != null)
			{
				uploader.clear();
			}
		}

		this.uploaders.clear();
	}
}
