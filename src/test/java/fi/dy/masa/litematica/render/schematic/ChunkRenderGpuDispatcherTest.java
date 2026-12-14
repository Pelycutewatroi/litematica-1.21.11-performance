package fi.dy.masa.litematica.render.schematic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.atomic.AtomicInteger;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;

class ChunkRenderGpuDispatcherTest
{
	@Test
	void primitiveKeysReturnExistingUploaderWithoutCallingFactoryAgain()
	{
		Long2ObjectOpenHashMap<Object> uploaders = new Long2ObjectOpenHashMap<>(4, 0.9f);
		AtomicInteger factoryCalls = new AtomicInteger();
		long index = 0x12345678ABCDEF01L;
		Object first = new Object();

		Object created = ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, index, key ->
		{
			factoryCalls.incrementAndGet();
			return first;
		});
		Object cached = ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, index, key ->
		{
			factoryCalls.incrementAndGet();
			return new Object();
		});

		assertSame(first, created);
		assertSame(first, cached);
		assertEquals(1, factoryCalls.get());
		assertEquals(1, uploaders.size());
	}

	@Test
	void distinctPrimitiveKeysRemainIndependentAcrossRemoval()
	{
		Long2ObjectOpenHashMap<Object> uploaders = new Long2ObjectOpenHashMap<>(4, 0.9f);
		long firstIndex = 0x12345678ABCDEF01L;
		long secondIndex = -0x12345678ABCDEF01L;
		Object first = new Object();
		Object second = new Object();

		assertSame(first, ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, firstIndex, key -> first));
		assertSame(second, ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, secondIndex, key -> second));
		assertSame(first, uploaders.get(firstIndex));
		assertSame(second, uploaders.get(secondIndex));
		assertEquals(2, uploaders.size());

		uploaders.remove(firstIndex);
		Object replacement = new Object();
		assertSame(replacement, ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, firstIndex, key -> replacement));
		assertNotSame(second, replacement);
		assertEquals(2, uploaders.size());
	}
}
