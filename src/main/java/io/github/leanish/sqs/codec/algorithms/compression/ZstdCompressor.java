/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec.algorithms.compression;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Objects;

import com.github.luben.zstd.Zstd;
import com.github.luben.zstd.ZstdIOException;
import com.github.luben.zstd.ZstdInputStreamNoFinalizer;
import com.google.errorprone.annotations.Immutable;

import io.github.leanish.sqs.codec.algorithms.CompressionLevel;

/**
 * Zstandard implementation of the compressor strategy.
 */
@Immutable
public class ZstdCompressor implements Compressor {

    private static final String ALGORITHM = "zstd";
    private static final int MIN_WINDOW_LOG = 10;
    private final CompressionLevel compressionLevel;

    public ZstdCompressor() {
        this(CompressionLevel.MEDIUM);
    }

    public ZstdCompressor(CompressionLevel compressionLevel) {
        this.compressionLevel = Objects.requireNonNull(compressionLevel, "compressionLevel");
    }

    /**
     * Compresses in one pass, so the frame records its content size and declares a window no larger than the payload.
     * A limit given to {@link #decompress} that allows the payload therefore allows its window too, where the loaded
     * native build supports the window log that limit needs. Compressing holds an output buffer about the size of the
     * payload, which gives one-pass compression an input ceiling just below 2 GiB.
     */
    @Override
    public byte[] compress(byte[] payload) {
        try {
            return Zstd.compress(payload, zstdLevel(compressionLevel));
        } catch (RuntimeException e) {
            throw CompressionException.compress(ALGORITHM, e);
        }
    }

    @Override
    public byte[] decompress(byte[] payload, int maxLength) {
        BoundedReads.requireNonNegative(maxLength);
        try (ByteArrayInputStream compressedStream = new ByteArrayInputStream(payload);
                ZstdInputStreamNoFinalizer inputStream = new ZstdInputStreamNoFinalizer(compressedStream)) {
            // Caps the window, not native memory: zstd's buffers add block overhead.
            inputStream.setLongMax(windowLogFor(maxLength));
            return BoundedReads.readAtMost(inputStream, maxLength, ALGORITHM);
        } catch (DecompressedPayloadTooLargeException e) {
            throw e;
        } catch (ZstdIOException e) {
            if (e.getErrorCode() == Zstd.errFrameParameterWindowTooLarge()) {
                throw DecompressedPayloadTooLargeException.windowOverLimit(ALGORITHM, maxLength, e);
            }
            throw CompressionException.decompress(ALGORITHM, e);
        } catch (IOException | RuntimeException e) {
            throw CompressionException.decompress(ALGORITHM, e);
        }
    }

    /**
     * Decompresses {@code payload}, producing at most 16 MiB (the interceptor's default limit).
     *
     * @param payload the compressed bytes
     * @return the decompressed bytes
     * @deprecated use {@link #decompress(byte[], int)}, which takes the limit
     */
    @Deprecated(since = "0.6.0")
    @Override
    public byte[] decompress(byte[] payload) {
        return Compressor.super.decompress(payload);
    }

    /**
     * The smallest window log (at least zstd's minimum, 10) whose window holds {@code maxLength} bytes.
     */
    static int windowLogFor(int maxLength) {
        return Math.max(MIN_WINDOW_LOG, Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(maxLength, 1) - 1));
    }

    /**
     * Maps relative levels onto zstd's scale: 1, 2, default, 16, max.
     */
    static int zstdLevel(CompressionLevel compressionLevel) {
        return switch (compressionLevel) {
            case MINIMUM -> 1;
            case LOW -> 2;
            case MEDIUM -> Zstd.defaultCompressionLevel();
            case HIGH -> 16;
            case MAXIMUM -> Zstd.maxCompressionLevel();
        };
    }
}
