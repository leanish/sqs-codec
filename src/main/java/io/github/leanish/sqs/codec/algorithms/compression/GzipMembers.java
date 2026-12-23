/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec.algorithms.compression;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipException;

// Replaces GZIPInputStream, which recurses on empty members, so a small payload full of them overflowed the stack:
// https://github.com/leanish/sqs-codec/security/advisories/GHSA-37pv-8c5v-wqvw
final class GzipMembers {

    private static final int GZIP_MAGIC = 0x8b1f;
    private static final int DEFLATE_METHOD = 8;
    private static final int FHCRC = 2;
    private static final int FEXTRA = 4;
    private static final int FNAME = 8;
    private static final int FCOMMENT = 16;
    private static final int MTIME_XFL_AND_OS_LENGTH = 4 + 1 + 1;
    private static final int BUFFER_SIZE = 8192;

    private final byte[] payload;
    private final int maxLength;
    private final String algorithm;
    private final ByteArrayOutputStream output;
    private final byte[] buffer = new byte[BUFFER_SIZE];
    private final CRC32 crc = new CRC32();
    private final Inflater inflater = new Inflater(true);
    private int position;

    private GzipMembers(byte[] payload, int maxLength, String algorithm) {
        this.payload = payload;
        this.maxLength = maxLength;
        this.algorithm = algorithm;
        this.output = new ByteArrayOutputStream(Math.min(maxLength, BUFFER_SIZE));
    }

    static byte[] inflate(byte[] payload, int maxLength, String algorithm) throws IOException {
        GzipMembers members = new GzipMembers(payload, maxLength, algorithm);
        try {
            return members.inflateAll();
        } finally {
            members.inflater.end();
        }
    }

    private byte[] inflateAll() throws IOException {
        readHeader();
        do {
            inflateMember();
            readTrailer();
        } while (readNextHeader());
        return output.toByteArray();
    }

    private void inflateMember() throws IOException {
        inflater.reset();
        crc.reset();
        inflater.setInput(payload, position, payload.length - position);
        while (!inflater.finished()) {
            int read = inflateOnce();
            if (read > maxLength - output.size()) {
                throw DecompressedPayloadTooLargeException.exceeds(algorithm, maxLength);
            }
            output.write(buffer, 0, read);
            crc.update(buffer, 0, read);
        }
        position = payload.length - inflater.getRemaining();
    }

    private int inflateOnce() throws IOException {
        int read;
        try {
            read = inflater.inflate(buffer);
        } catch (DataFormatException e) {
            throw new ZipException(e.getMessage());
        }
        // Raw deflate has no preset dictionary, so only missing input should stop it. Anything else is refused, because
        // retrying it could loop forever.
        if (read == 0 && !inflater.finished()) {
            throw inflater.needsInput()
                    ? new EOFException("Unexpected end of ZLIB input stream")
                    : new ZipException("Inflater stopped without output or end of stream");
        }
        return read;
    }

    private void readTrailer() throws IOException {
        if (readUnsignedInt() != crc.getValue()
                || readUnsignedInt() != (inflater.getBytesWritten() & 0xffffffffL)) {
            throw new ZipException("Corrupt GZIP trailer");
        }
    }

    private boolean readNextHeader() {
        if (position == payload.length) {
            return false;
        }
        try {
            readHeader();
            return true;
        } catch (EOFException | ZipException e) {
            // Not a failure: GZIPInputStream ignores what follows the last member too.
            return false;
        }
    }

    private void readHeader() throws EOFException, ZipException {
        int start = position;
        if (readUnsignedShort() != GZIP_MAGIC) {
            throw new ZipException("Not in GZIP format");
        }
        if (readUnsignedByte() != DEFLATE_METHOD) {
            throw new ZipException("Unsupported compression method");
        }
        int flags = readUnsignedByte();
        skip(MTIME_XFL_AND_OS_LENGTH);
        if ((flags & FEXTRA) == FEXTRA) {
            skip(readUnsignedShort());
        }
        if ((flags & FNAME) == FNAME) {
            skipZeroTerminated();
        }
        if ((flags & FCOMMENT) == FCOMMENT) {
            skipZeroTerminated();
        }
        if ((flags & FHCRC) == FHCRC) {
            crc.reset();
            crc.update(payload, start, position - start);
            if (readUnsignedShort() != (int) (crc.getValue() & 0xffff)) {
                throw new ZipException("Corrupt GZIP header");
            }
        }
    }

    private void skipZeroTerminated() throws EOFException {
        while (readUnsignedByte() != 0) {
            // skips the field up to and including its terminator
        }
    }

    private void skip(int count) throws EOFException {
        if (count > payload.length - position) {
            throw new EOFException();
        }
        position += count;
    }

    private int readUnsignedByte() throws EOFException {
        if (position >= payload.length) {
            throw new EOFException();
        }
        return payload[position++] & 0xff;
    }

    private int readUnsignedShort() throws EOFException {
        return readUnsignedByte() | readUnsignedByte() << 8;
    }

    private long readUnsignedInt() throws EOFException {
        return readUnsignedShort() | (long) readUnsignedShort() << 16;
    }
}
