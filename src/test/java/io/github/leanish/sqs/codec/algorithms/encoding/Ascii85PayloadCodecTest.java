/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec.algorithms.encoding;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Ascii85PayloadCodecTest {

    @Test
    void ascii85_roundTrip() {
        Ascii85PayloadCodec ascii85Codec = Ascii85PayloadCodec.instance();

        String payload = "{\"value\":42}";
        byte[] encoded = ascii85Codec.encode(payload.getBytes(StandardCharsets.UTF_8));
        byte[] decoded = ascii85Codec.decode(encoded);

        assertThat(new String(decoded, StandardCharsets.UTF_8))
                .isEqualTo(payload);
    }

    @Test
    void ascii85_knownValues() {
        Ascii85PayloadCodec ascii85Codec = Ascii85PayloadCodec.instance();

        assertThat(ascii85Codec.encodeToString("Man ".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo("9jqo^");
        assertThat(ascii85Codec.encodeToString(new byte[] {0, 0, 0, 0}))
                .isEqualTo("!!!!!");
        assertThat(ascii85Codec.encodeToString(new byte[] {0}))
                .isEqualTo("!!");
        assertThat(ascii85Codec.encodeToString(new byte[] {0, 0}))
                .isEqualTo("!!!");
        assertThat(ascii85Codec.encodeToString(new byte[] {0, 0, 0}))
                .isEqualTo("!!!!");
        assertThat(new String(ascii85Codec.decode("9jqo^".getBytes(StandardCharsets.US_ASCII)), StandardCharsets.US_ASCII))
                .isEqualTo("Man ");
    }

    @Test
    void ascii85_maximumChunkRoundTrip() {
        Ascii85PayloadCodec ascii85Codec = Ascii85PayloadCodec.instance();
        byte[] maximumChunk = {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff};

        assertThat(ascii85Codec.encodeToString(maximumChunk))
                .isEqualTo("s8W-!");
        assertThat(ascii85Codec.decode("s8W-!".getBytes(StandardCharsets.US_ASCII)))
                .containsExactly(maximumChunk);
    }

    @Test
    void ascii85_emptyPayload() {
        Ascii85PayloadCodec ascii85Codec = Ascii85PayloadCodec.instance();

        assertThat(ascii85Codec.encode(new byte[0]))
                .isEmpty();
        assertThat(ascii85Codec.decode(new byte[0]))
                .isEmpty();
    }

    @Test
    void ascii85_rejectsNonCanonicalPayload() {
        assertThatThrownBy(() -> Ascii85PayloadCodec.instance().decode("z".getBytes(StandardCharsets.US_ASCII)))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid ascii85 payload")
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ascii85_rejectsOverflowingChunk() {
        assertThatThrownBy(() -> Ascii85PayloadCodec.instance().decode("uuuuu".getBytes(StandardCharsets.US_ASCII)))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid ascii85 payload")
                .cause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ASCII85 chunk exceeds 32-bit range");
    }

    @Test
    void ascii85_rejectsOverflowingTrailingChunk() {
        assertThatThrownBy(() -> Ascii85PayloadCodec.instance().decode("uuuu".getBytes(StandardCharsets.US_ASCII)))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid ascii85 payload")
                .cause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ASCII85 chunk exceeds 32-bit range");
    }

    @Test
    void ascii85_rejectsSingleCharacterTail() {
        assertThatThrownBy(() -> Ascii85PayloadCodec.instance().decode("u".getBytes(StandardCharsets.US_ASCII)))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid ascii85 payload")
                .cause()
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ASCII85 payload cannot end with a single character");
    }

    @Test
    void ascii85_roundTripsSequentialPayloadsFrom0To260Bytes() {
        Ascii85PayloadCodec ascii85Codec = Ascii85PayloadCodec.instance();

        for (int length = 0; length <= 260; length++) {
            byte[] payload = new byte[length];
            for (int index = 0; index < length; index++) {
                payload[index] = (byte) (index + length);
            }

            assertThat(ascii85Codec.decode(ascii85Codec.encode(payload)))
                    .as("payload of %d bytes", length)
                    .containsExactly(payload);
        }
    }

    // Fixed values, checked against Python's a85encode, so a change to how these are written fails here.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '|', textBlock = """
            ff, rr
            ffff, s8N
            ffffff, s8W*
            4d, 9`
            4d61, 9jn
            4d616e, 9jqo
            4d616e20ff, 9jqo^rr
            """)
    void ascii85_writesStandardFormOfPartialGroups(String payloadHex, String encoded) {
        Ascii85PayloadCodec ascii85Codec = Ascii85PayloadCodec.instance();
        byte[] payload = HexFormat.of().parseHex(payloadHex);

        assertThat(ascii85Codec.encodeToString(payload))
                .isEqualTo(encoded);
        assertThat(ascii85Codec.decode(encoded.getBytes(StandardCharsets.US_ASCII)))
                .containsExactly(payload);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '|', textBlock = """
            !", 00
            !!", 0000
            !!!", 000000
            !!!!!!", 0000000000
            |s8W,|, ffffff
            """)
    void ascii85_acceptsOtherSpellingsOfPartialGroup(String encoded, String payloadHex) {
        assertThat(Ascii85PayloadCodec.instance().decode(encoded.getBytes(StandardCharsets.US_ASCII)))
                .containsExactly(HexFormat.of().parseHex(payloadHex));
    }

    // One above the largest group that fits in 32 bits, partial and full.
    @ParameterizedTest
    @ValueSource(strings = {"s8W-", "s8W-\""})
    void ascii85_refusesFirstGroupOver32Bits(String encoded) {
        assertThatThrownBy(() -> Ascii85PayloadCodec.instance().decode(encoded.getBytes(StandardCharsets.US_ASCII)))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid ascii85 payload")
                .cause()
                .hasMessage("ASCII85 chunk exceeds 32-bit range");
    }

    // No input leaves a single trailing character: that is refused by length, before its characters are checked.
    @ParameterizedTest
    @ValueSource(strings = {
            "9jqo ", " 9jqo", "9jqo\n", "9jq o", "9jqo\t",
            "<~9jqo^~>", "z!!", "!!!!!z!!", "9jqo^y!!", "zzzzz", "yyyyy", "vvvvv", "    ", "9jq\u00e9"
    })
    void ascii85_refusesOtherDialects(String encoded) {
        assertThatThrownBy(() -> Ascii85PayloadCodec.instance().decode(encoded.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid ascii85 payload")
                .cause()
                .hasMessage("ASCII85 payload contains an invalid character");
    }
}
