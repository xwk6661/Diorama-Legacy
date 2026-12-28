package dev.diorama.gtnh.client;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import org.jspecify.annotations.Nullable;

import dev.diorama.gtnh.diagnostic.ProbePixels;

/** CPU-side equivalent of vanilla's DynamicTexture upload, restricted to one rectangle. Render thread only. */
final class HudTexturePatchPixels {

    private static @Nullable ByteBuffer scratchBytes;
    private static @Nullable IntBuffer scratchInts;

    private HudTexturePatchPixels() {}

    static IntBuffer pack(int[] abgr, int stride, int rows, int x, int y, int width, int height, boolean anaglyph) {
        if (stride <= 0 || rows <= 0
            || (long) stride * rows != abgr.length
            || x < 0
            || y < 0
            || width <= 0
            || height <= 0
            || x > stride - width
            || y > rows - height) throw new IllegalArgumentException("Invalid HUD texture patch bounds");
        int pixelCount = Math.multiplyExact(width, height);
        int byteCount = Math.multiplyExact(pixelCount, Integer.BYTES);
        IntBuffer packed = scratchInts;
        if (scratchBytes == null || packed == null || scratchBytes.capacity() < byteCount) {
            scratchBytes = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder());
            packed = scratchBytes.asIntBuffer();
            scratchInts = packed;
        }
        ((Buffer) packed).clear();
        ((Buffer) packed).limit(pixelCount);
        for (int row = y; row < y + height; row++) {
            int start = row * stride + x;
            for (int i = start; i < start + width; i++) {
                int argb = ProbePixels.argb(abgr[i]);
                packed.put(anaglyph ? anaglyph(argb) : argb);
            }
        }
        ((Buffer) packed).flip();
        return packed;
    }

    private static int anaglyph(int argb) {
        int red = (argb >>> 16) & 255;
        int green = (argb >>> 8) & 255;
        int blue = argb & 255;
        int grey = (red * 30 + green * 59 + blue * 11) / 100;
        int outGreen = (red * 30 + green * 70) / 100;
        int outBlue = (red * 30 + blue * 70) / 100;
        return (argb & 0xFF000000) | (grey << 16) | (outGreen << 8) | outBlue;
    }
}
