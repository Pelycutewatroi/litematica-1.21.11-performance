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

import org.junit.jupiter.api.Test;

class ChunkRenderGpuDispatcherTest
{
	@Test
	void concurrentMissCreatesAndReturnsExactlyOneUploader() throws Exception
	{
		int callers = 32;
		ConcurrentHashMap<Long, Object> uploaders = new ConcurrentHashMap<>();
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
					results[index] = ChunkRenderGpuDispatcher.getOrCreateUploader(uploaders, 42L, key ->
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

		assertEquals(1, created.get(), "Concurrent misses must create one uploader");
		for (Object result : results)
		{
			assertSame(results[0], result, "Every caller must receive the mapped uploader");
		}
	}
}
