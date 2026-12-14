package fi.dy.masa.litematica.render.schematic;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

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
	// Only boxed keys are cached here; uploader values remain authoritative in the protected map.
	private final Long2ObjectOpenHashMap<Long> boxedUploaderKeys;

	protected ChunkRenderGpuDispatcher(WorldSchematic world, IWorldSchematicRenderer renderer)
	{
		this.uploaders = new ConcurrentHashMap<>(1024, 0.9f, 2);
		this.boxedUploaderKeys = new Long2ObjectOpenHashMap<>(1024, 0.9f);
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
			Long boxedIndex = getOrCreateBoxedKey(this.boxedUploaderKeys, index);
			return getOrCreateUploader(this.uploaders, boxedIndex, this.uploaderFactory);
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

	static Long getOrCreateBoxedKey(Long2ObjectOpenHashMap<Long> boxedKeys, long index)
	{
		Long existing = boxedKeys.get(index);

		if (existing != null)
		{
			return existing;
		}

		Long created = index;
		boxedKeys.put(index, created);

		return created;
	}

	static <V> V getOrCreateUploader(ConcurrentHashMap<Long, V> uploaders, Long index, Function<Long, ? extends V> factory)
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
			this.boxedUploaderKeys.remove(index);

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
		this.boxedUploaderKeys.clear();
	}
}
