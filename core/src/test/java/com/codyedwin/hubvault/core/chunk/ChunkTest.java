package com.codyedwin.hubvault.core.chunk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ChunkTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static void expectIllegal(Runnable r) {
        try {
            r.run();
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void planComputesBoundaries() {
        ChunkPlan empty = ChunkPlan.forFile(0, ChunkSize.DEFAULT);
        assertEquals(1, empty.chunkCount());
        assertEquals(0, empty.sizeOf(0));
        assertEquals(0, empty.offsetOf(0));

        ChunkPlan one = ChunkPlan.forFile(1, ChunkSize.DEFAULT);
        assertEquals(1, one.chunkCount());
        assertEquals(1, one.sizeOf(0));

        int cs = ChunkSize.MIN;
        ChunkPlan exact = ChunkPlan.forFile(cs, cs);
        assertEquals(1, exact.chunkCount());
        assertEquals(cs, exact.sizeOf(0));

        ChunkPlan over = ChunkPlan.forFile(cs + 1L, cs);
        assertEquals(2, over.chunkCount());
        assertEquals(cs, over.sizeOf(0));
        assertEquals(1, over.sizeOf(1));
        assertEquals(cs, over.offsetOf(1));

        ChunkPlan fivish = ChunkPlan.forFile(4L * 1024 * 1024 + 1, ChunkSize.DEFAULT);
        assertEquals(5, fivish.chunkCount());
        assertEquals(1, fivish.sizeOf(4));
        assertEquals(4L * 1024 * 1024, fivish.offsetOf(4));

        ChunkPlan max = ChunkPlan.forFile(ChunkSize.MAX * 10L, ChunkSize.MAX);
        assertEquals(10, max.chunkCount());
        assertEquals(ChunkSize.MAX, max.sizeOf(9));

        expectIllegal(() -> ChunkPlan.forFile(-1, ChunkSize.DEFAULT));
        expectIllegal(() -> ChunkPlan.forFile(10, 1000));
        expectIllegal(() -> ChunkPlan.forFile(10, ChunkSize.DEFAULT).sizeOf(1));
        expectIllegal(() -> ChunkPlan.forFile(10, ChunkSize.DEFAULT).offsetOf(-1));
        expectIllegal(() -> ChunkPlan.forFile(10, ChunkSize.DEFAULT)
                .requireConsistent(11, ChunkSize.DEFAULT, 1));
        expectIllegal(() -> ChunkSize.requireAllowed(12345));
        assertEquals(ChunkPlan.forFile(10, ChunkSize.DEFAULT),
                ChunkPlan.forFile(10, ChunkSize.DEFAULT));
    }

    @Test
    public void sha256MatchesKnownVectorsAndStreams() throws Exception {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                Sha256.hash(new byte[0]));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Sha256.hash("abc".getBytes(StandardCharsets.UTF_8)));
        byte[] data = "hello hubvault".getBytes(StandardCharsets.UTF_8);
        assertEquals(Sha256.hash(data),
                Sha256.hash(new ByteArrayInputStream(data)));
        assertEquals(Sha256.hash(data), Sha256.hash(data, 0, data.length));
        assertEquals("0a", Sha256.hex(new byte[] {10}));
        assertTrue(Sha256.constantTimeEquals(Sha256.hash(data), Sha256.hash(data)));
        assertFalse(Sha256.constantTimeEquals(Sha256.hash(data), Sha256.hash(new byte[] {1})));
        assertFalse(Sha256.constantTimeEquals(null, "x"));
        assertFalse(Sha256.constantTimeEquals("x", null));
        expectIllegal(() -> Sha256.hash((byte[]) null));
        expectIllegal(() -> Sha256.hash(data, 0, data.length + 1));
        try {
            Sha256.hash((InputStream) null);
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void readerStreamsChunksAndDetectsShortOrTrailingSources() throws Exception {
        int chunkSize = ChunkSize.MIN;
        byte[] data = new byte[chunkSize + 123];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 7);
        }
        ChunkPlan plan = ChunkPlan.forFile(data.length, chunkSize);
        try (ChunkSource source = ChunkSources.of(data)) {
            ChunkReader reader = new ChunkReader(source, plan);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            List<String> hashes = new ArrayList<>();
            while (reader.hasNext()) {
                byte[] chunk = reader.next();
                hashes.add(Sha256.hash(chunk));
                out.write(chunk);
            }
            reader.verifyEndOfSource();
            assertArrayEquals(data, out.toByteArray());
            assertEquals(2, hashes.size());
            assertEquals(Sha256.hash(Arrays.copyOfRange(data, 0, chunkSize)), hashes.get(0));
            assertEquals(Sha256.hash(Arrays.copyOfRange(data, chunkSize, data.length)), hashes.get(1));
        }

        // Empty file yields one empty chunk.
        try (ChunkSource source = ChunkSources.of(new byte[0])) {
            ChunkReader reader = new ChunkReader(source, ChunkPlan.forFile(0, ChunkSize.MIN));
            assertEquals(0, reader.next().length);
            assertFalse(reader.hasNext());
            reader.verifyEndOfSource();
        }

        // Source that returns one byte at a time still assembles correctly.
        final int[] pos = {0};
        ChunkSource dribble = new ChunkSource() {
            @Override
            public long size() {
                return data.length;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                if (pos[0] >= data.length) {
                    return -1;
                }
                buffer[offset] = data[pos[0]++];
                return 1;
            }

            @Override
            public void close() {}
        };
        ChunkReader dribbleReader = new ChunkReader(dribble,
                ChunkPlan.forFile(data.length, chunkSize));
        byte[] first = dribbleReader.next();
        assertEquals(chunkSize, first.length);
        assertEquals(data[0], first[0]);
        assertEquals(data[chunkSize - 1], first[chunkSize - 1]);

        // Truncated source.
        byte[] shortData = Arrays.copyOf(data, data.length - 5);
        try (ChunkSource source = ChunkSources.of(shortData)) {
            ChunkReader reader = new ChunkReader(source, plan);
            reader.next();
            try {
                reader.next();
                fail("Expected early EOF");
            } catch (IOException e) {
                assertTrue(e.getMessage().contains("ended early"));
            }
        }

        // Trailing bytes beyond declared size.
        byte[] longData = Arrays.copyOf(data, data.length + 1);
        try (ChunkSource source = ChunkSources.of(longData)) {
            ChunkReader reader = new ChunkReader(source, plan);
            reader.next();
            reader.next();
            try {
                reader.verifyEndOfSource();
                fail("Expected trailing-data error");
            } catch (IOException e) {
                assertTrue(e.getMessage().contains("beyond the declared size"));
            }
        }

        // Declared size smaller than the stream clips the trailing bytes.
        try (ChunkSource clipped = ChunkSources.of(new ByteArrayInputStream(longData), data.length)) {
            ChunkReader reader = new ChunkReader(clipped, plan);
            reader.next();
            assertEquals(123, reader.next().length);
            reader.verifyEndOfSource();
        }

        // Reading past the end is rejected.
        try (ChunkSource source = ChunkSources.of(new byte[0])) {
            ChunkReader reader = new ChunkReader(source, ChunkPlan.forFile(0, ChunkSize.MIN));
            reader.next();
            try {
                reader.next();
                fail("Expected no-more-chunks error");
            } catch (IOException e) {
                assertTrue(e.getMessage().contains("No more chunks"));
            }
        }
        expectIllegal(() -> new ChunkReader(null, plan));
        expectIllegal(() -> ChunkSources.of((byte[]) null));
    }

    @Test
    public void fileSourceAndSinkRoundTrip() throws Exception {
        File src = tmp.newFile("source.bin");
        byte[] data = new byte[ChunkSize.MIN + 17];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i ^ 0x5a);
        }
        try (java.io.FileOutputStream fos = new java.io.FileOutputStream(src)) {
            fos.write(data);
        }
        File dst = new File(tmp.getRoot(), "restored.bin");
        ChunkPlan plan = ChunkPlan.forFile(data.length, ChunkSize.MIN);
        try (ChunkSource source = ChunkSources.of(src)) {
            ChunkReader reader = new ChunkReader(source, plan);
            ChunkSink sink = new ChunkSink.FileSink(dst);
            while (reader.hasNext()) {
                byte[] chunk = reader.next();
                sink.write(chunk, 0, chunk.length);
            }
            sink.finish();
            sink.finish();
            reader.verifyEndOfSource();
        }
        try (java.io.FileInputStream fis = new java.io.FileInputStream(dst)) {
            byte[] restored = new byte[(int) dst.length()];
            assertEquals(restored.length, fis.read(restored));
            assertArrayEquals(data, restored);
        }

        // Abort removes the partial file.
        File partial = new File(tmp.getRoot(), "partial.bin");
        ChunkSink sink = new ChunkSink.FileSink(partial);
        sink.write(new byte[] {1, 2, 3}, 0, 3);
        assertTrue(partial.exists());
        sink.abort();
        assertFalse(partial.exists());
        sink.abort();
        try {
            sink.write(new byte[] {1}, 0, 1);
            fail("Expected closed sink");
        } catch (IOException expected) {
        }
        try {
            sink.finish();
            fail("Expected aborted sink error");
        } catch (IOException expected) {
        }

        try {
            ChunkSources.of(new File(tmp.getRoot(), "missing.bin"));
            fail("Expected missing file");
        } catch (IOException expected) {
        }
        try {
            new ChunkSink.FileSink(null);
            fail("Expected missing destination error");
        } catch (IOException expected) {
        }
    }

    @Test
    public void boundedPrefetchRespectsOrderAndInFlightBound() throws Exception {
        final int count = 6;
        final AtomicInteger inFlight = new AtomicInteger();
        final AtomicInteger maxSeen = new AtomicInteger();
        final AtomicInteger submitted = new AtomicInteger();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        try (BoundedPrefetch<Integer> prefetch = new BoundedPrefetch<>(count, 1, index -> {
            int now = inFlight.incrementAndGet();
            maxSeen.accumulateAndGet(now, Math::max);
            submitted.incrementAndGet();
            try {
                Thread.sleep(15);
                return index * 10;
            } finally {
                inFlight.decrementAndGet();
            }
        })) {
            assertEquals(2, prefetch.maxInFlight());
            List<Integer> got = new ArrayList<>();
            while (prefetch.hasNext()) {
                got.add(prefetch.next());
                // At most lookahead+1 tasks are ever queued/submitted ahead.
                assertTrue(submitted.get() - got.size() <= prefetch.maxInFlight());
            }
            assertEquals(Arrays.asList(0, 10, 20, 30, 40, 50), got);
            assertTrue(maxSeen.get() <= 2);
        } catch (Throwable t) {
            failure.set(t);
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }

        // Lookahead is clamped to 2 and zero works synchronously in order.
        try (BoundedPrefetch<Integer> noAhead =
                     new BoundedPrefetch<>(3, -5, index -> index + 1)) {
            assertEquals(1, noAhead.maxInFlight());
            assertEquals(Integer.valueOf(1), noAhead.next());
            assertEquals(Integer.valueOf(2), noAhead.next());
            assertEquals(Integer.valueOf(3), noAhead.next());
            assertFalse(noAhead.hasNext());
        }
        try (BoundedPrefetch<Integer> clamped =
                     new BoundedPrefetch<>(3, 99, index -> index)) {
            assertEquals(3, clamped.maxInFlight());
        }

        // Loader failure surfaces at the failing index.
        try (BoundedPrefetch<Integer> failing = new BoundedPrefetch<>(4, 1, index -> {
            if (index == 2) {
                throw new IOException("boom at 2");
            }
            return index;
        })) {
            assertEquals(Integer.valueOf(0), failing.next());
            assertEquals(Integer.valueOf(1), failing.next());
            try {
                failing.next();
                fail("Expected loader failure");
            } catch (IOException e) {
                assertEquals("boom at 2", e.getMessage());
            }
        }

        // Closing early cancels pending work and releases the consumer.
        CountDownLatch started = new CountDownLatch(1);
        BoundedPrefetch<Integer> slow = new BoundedPrefetch<>(10, 2, index -> {
            started.countDown();
            Thread.sleep(10_000);
            return index;
        });
        Thread consumer = new Thread(() -> {
            try {
                slow.next();
            } catch (Exception ignored) {
                // closed while waiting
            }
        });
        consumer.start();
        assertTrue(started.await(2, TimeUnit.SECONDS));
        slow.close();
        consumer.join(3000);
        assertFalse(consumer.isAlive());
        slow.close();
        assertFalse(slow.hasNext());
        try {
            slow.next();
            fail("Expected closed prefetch error");
        } catch (IllegalStateException expected) {
        }
    }
}
