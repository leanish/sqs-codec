/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec.algorithms;

import io.github.leanish.sqs.codec.CodecException;

/**
 * Thrown for an unsupported algorithm id, or for a compression level the algorithm doesn't take.
 */
public class UnsupportedAlgorithmException extends CodecException {

    public UnsupportedAlgorithmException(String message) {
        super(message);
    }

    public static UnsupportedAlgorithmException compression(String value) {
        return new UnsupportedAlgorithmException("Unsupported payload compression: " + value);
    }

    public static UnsupportedAlgorithmException checksum(String value) {
        return new UnsupportedAlgorithmException("Unsupported checksum algorithm: " + value);
    }

    public static UnsupportedAlgorithmException compressionLevel(
            CompressionAlgorithm compressionAlgorithm,
            CompressionLevel compressionLevel) {
        return new UnsupportedAlgorithmException(
                "Compression level " + compressionLevel
                        + " is not supported for compression algorithm " + compressionAlgorithm.id());
    }

    public static UnsupportedAlgorithmException encoding(String value) {
        return new UnsupportedAlgorithmException("Unsupported payload encoding: " + value);
    }
}
