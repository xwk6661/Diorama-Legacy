package dev.diorama.gtnh.client;

import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import dev.diorama.Projection;
import dev.diorama.bake.Mipmaps;
import dev.diorama.gtnh.capture.TerrainMetrics;
import dev.diorama.gtnh.capture.TerrainPreview;

/**
 * Multi-threaded background baker pool matching upstream Diorama's MapLevel.BAKERS design
 * (low-priority daemon threads so tile raytracing and mipmap generation never starve the client).
 */
public final class TerrainPreviewJob implements AutoCloseable {

    static final int MAX_CONCURRENT = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 3));
    private static final AtomicInteger THREAD_ID = new AtomicInteger();
    private static final ExecutorService BAKERS = Executors.newFixedThreadPool(MAX_CONCURRENT, task -> {
        Thread thread = new Thread(task, "diorama-baker-" + THREAD_ID.incrementAndGet());
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY + 1);
        return thread;
    });

    private volatile @Nullable Future<?> future;
    private volatile @Nullable TerrainPreviewFrame frame;
    private volatile @Nullable String failure;
    private volatile boolean done;
    private volatile boolean discarded;

    private TerrainPreviewJob(Supplier<TerrainPreviewFrame> task) {
        Objects.requireNonNull(task, "task");
        this.future = BAKERS.submit(() -> run(task));
    }

    static TerrainPreviewJob startDetail(TerrainPreview.Work work, int @Nullable [] history, byte @Nullable [] historyLight) {
        return new TerrainPreviewJob(() -> detailFrame(() -> work.bakeDetailWithLight(history, historyLight)));
    }

    static TerrainPreviewJob startDetailPatches(TerrainPreview.Work work, int[] history, byte @Nullable [] historyLight, BitSet patches) {
        BitSet detached = (BitSet) patches.clone();
        return new TerrainPreviewJob(() -> detailFrame(() -> work.bakeDetailPatchesWithLight(history, historyLight, detached)));
    }

    private static TerrainPreviewFrame detailFrame(Supplier<TerrainPreview.Work.DetailOutput> bake) {
        if (!TerrainMetrics.ENABLED) {
            TerrainPreview.Work.DetailOutput out = bake.get();
            int[] pixels = out.pixels();
            int[][] mips = prebuildMips(pixels);
            return new TerrainPreviewFrame(pixels, null, null, false, out.blockLight(), mips);
        }
        long started = System.nanoTime();
        try {
            TerrainPreview.Work.DetailOutput out = bake.get();
            int[] pixels = out.pixels();
            int[][] mips = prebuildMips(pixels);
            return new TerrainPreviewFrame(pixels, null, null, false, out.blockLight(), mips);
        } finally {
            TerrainMetrics.record(TerrainMetrics.Phase.HUD_BAKE, System.nanoTime() - started);
        }
    }

    private static int @Nullable [][] prebuildMips(int @Nullable [] pixels) {
        if (pixels == null || pixels.length != Projection.TILE_PIXELS * Projection.TILE_PIXELS) return null;
        return Mipmaps.build(pixels, Projection.TILE_PIXELS);
    }

    private void run(Supplier<TerrainPreviewFrame> input) {
        if (this.discarded) {
            this.done = true;
            return;
        }
        TerrainPreviewFrame output = null;
        String error = null;
        try {
            output = Objects.requireNonNull(input.get(), "preview result");
        } catch (Throwable failed) {
            error = failed.getClass().getSimpleName() + ": " + failed.getMessage();
        } finally {
            if (!this.discarded) {
                this.frame = output;
                this.failure = error;
            }
            this.done = true;
        }
    }

    public boolean done() {
        return this.done;
    }

    public @Nullable String failure() {
        return this.failure;
    }

    public @Nullable TerrainPreviewFrame takeFrame() {
        TerrainPreviewFrame result = this.frame;
        this.frame = null;
        return result;
    }

    @Override
    public void close() {
        this.discarded = true;
        Future<?> f = this.future;
        if (f != null) f.cancel(false);
        this.frame = null;
        this.failure = null;
    }
}
