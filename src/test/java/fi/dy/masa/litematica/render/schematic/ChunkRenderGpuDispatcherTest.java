package fi.dy.masa.litematica.render.schematic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;

class ChunkRenderGpuDispatcherTest
{
	@Test
	void boxedKeyCacheReusesLongForWidePackedCoordinates()
	{
		Long2ObjectOpenHashMap<Long> boxedKeys = new Long2ObjectOpenHashMap<>(4, 0.9f);
		long index = 0x12345678ABCDEF01L;

		Long first = ChunkRenderGpuDispatcher.getOrCreateBoxedKey(boxedKeys, index);
		Long second = ChunkRenderGpuDispatcher.getOrCreateBoxedKey(boxedKeys, index);

		assertSame(first, second);
		assertEquals(index, first.longValue());
		assertEquals(1, boxedKeys.size());
	}

	@Test
	void uploaderLookupsContinueToObserveDirectProtectedMapChanges()
	{
		ConcurrentHashMap<Long, Object> uploaders = new ConcurrentHashMap<>();
		Long key = ChunkRenderGpuDispatcher.getOrCreateBoxedKey(new Long2ObjectOpenHashMap<>(), 0x12345678ABCDEF01L);
		AtomicInteger factoryCalls = new AtomicInteger();
		Object directlyAdded = new Object();
		Object directlyReplaced = new Object();

		uploaders.put(key, directlyAdded);
		assertSame(directlyAdded, ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, key, failingFactory(factoryCalls)));
		uploaders.put(key, directlyReplaced);
		assertSame(directlyReplaced, ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, key, failingFactory(factoryCalls)));
		assertEquals(0, factoryCalls.get());

		uploaders.remove(key);
		Object recreated = new Object();
		assertSame(recreated, ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, key, ignored ->
		{
			factoryCalls.incrementAndGet();
			return recreated;
		}));
		assertEquals(1, factoryCalls.get());
	}

	@Test
	void concurrentMissesPublishExactlyOneUploader() throws Exception
	{
		int callers = 32;
		ConcurrentHashMap<Long, Object> uploaders = new ConcurrentHashMap<>();
		Long key = ChunkRenderGpuDispatcher.getOrCreateBoxedKey(new Long2ObjectOpenHashMap<>(), 0x12345678ABCDEF01L);
		AtomicInteger created = new AtomicInteger();
		CountDownLatch ready = new CountDownLatch(callers);
		CountDownLatch start = new CountDownLatch(1);
		Object[] results = new Object[callers];

		try (ExecutorService executor = Executors.newFixedThreadPool(callers))
		{
			@SuppressWarnings("unchecked")
			Future<Void>[] futures = new Future[callers];

			for (int i = 0; i < callers; ++i)
			{
				final int index = i;
				futures[i] = executor.submit(() ->
				{
					ready.countDown();
					if (!start.await(10, TimeUnit.SECONDS))
					{
						throw new AssertionError("Timed out waiting for concurrent start");
					}
					results[index] = ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, key, ignored ->
					{
						created.incrementAndGet();
						return new Object();
					});
					return null;
				});
			}

			if (!ready.await(10, TimeUnit.SECONDS))
			{
				throw new AssertionError("Not all callers reached the start barrier");
			}
			start.countDown();

			for (Future<Void> future : futures)
			{
				future.get(10, TimeUnit.SECONDS);
			}
		}

		assertEquals(1, created.get());
		for (Object result : results)
		{
			assertSame(results[0], result);
		}
	}

	private static Function<Long, Object> failingFactory(AtomicInteger calls)
	{
		return ignored ->
		{
			calls.incrementAndGet();
			throw new AssertionError("Factory must not run for an existing mapping");
		};
	}
}
