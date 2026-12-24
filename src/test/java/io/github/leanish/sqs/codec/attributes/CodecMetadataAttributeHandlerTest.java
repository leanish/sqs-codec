/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec.attributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.leanish.sqs.codec.CodecConfiguration;
import io.github.leanish.sqs.codec.algorithms.ChecksumAlgorithm;
import io.github.leanish.sqs.codec.algorithms.CompressionAlgorithm;
import io.github.leanish.sqs.codec.algorithms.EncodingAlgorithm;
import io.github.leanish.sqs.codec.algorithms.UnsupportedAlgorithmException;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;

class CodecMetadataAttributeHandlerTest {

    @ParameterizedTest
    @MethodSource("metadataCombinationCases")
    void fromAttributes_combinationMatrix(
            String rawMetadata,
            CompressionAlgorithm compressionAlgorithm,
            EncodingAlgorithm encodingAlgorithm,
            ChecksumAlgorithm checksumAlgorithm,
            String expectedChecksumValue,
            String expectedCanonicalMetadata) {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(metadataAttributes(rawMetadata));

        assertThat(metadata.configuration())
                .isEqualTo(new CodecConfiguration(
                        CodecAttributes.VERSION_VALUE,
                        compressionAlgorithm,
                        encodingAlgorithm,
                        checksumAlgorithm));
        assertThat(metadata.checksumValue()).isEqualTo(expectedChecksumValue);
        assertThat(formattedMetadata(metadata)).isEqualTo(expectedCanonicalMetadata);
    }

    @ParameterizedTest
    @MethodSource("rawLengthCases")
    void fromAttributes_keepsTheRawLengthOnlyWithCompression(
            String rawMetadata,
            CodecConfiguration expectedConfiguration,
            String expectedChecksumValue,
            String expectedCanonicalMetadata) {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(metadataAttributes(rawMetadata));

        assertThat(metadata.configuration()).isEqualTo(expectedConfiguration);
        assertThat(metadata.checksumValue()).isEqualTo(expectedChecksumValue);
        assertThat(formattedMetadata(metadata)).isEqualTo(expectedCanonicalMetadata);
    }

    @Test
    void fromAttributes_readsTheRawLengthOnlyWithCompression() {
        assertThat(CodecMetadataAttributeHandler.fromAttributes(metadataAttributes("v=1;c=gzip;e=base64;h=none;l=0")).rawLength())
                .hasValue(0);
        assertThat(CodecMetadataAttributeHandler.fromAttributes(metadataAttributes("v=1;c=none;e=base64;h=none;l=7")).rawLength())
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ";l=", ";l=-1", ";l=abc", ";l=99999999999"})
    void fromAttributes_readsAnUnusableRawLengthAsAbsent(String rawLength) {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(
                metadataAttributes("v=1;c=gzip;e=base64;h=none" + rawLength));

        assertThat(metadata.configuration().version()).isEqualTo(CodecAttributes.VERSION_VALUE);
        assertThat(metadata.rawLength()).isEmpty();
    }

    @Test
    void fromAttributes_keepsAValidRawLength() {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(
                metadataAttributes("v=1;c=gzip;e=base64;h=none;l=+5"));

        assertThat(metadata.rawLength()).hasValue(5);
    }

    @Test
    void fromAttributes_keepsARawLengthOfZero() {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(
                metadataAttributes("v=1;c=gzip;e=base64;h=none;l=0"));

        assertThat(metadata.rawLength()).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "1.0", "1.1", "1.10", "1.2147483648", "  1.2  "})
    void fromAttributes_readsVersionOneAndItsMinorsAsVersionOne(String version) {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(
                metadataAttributes("v=" + version + ";c=gzip;e=base64;h=none;l=7"));

        assertThat(metadata.configuration().version()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2", "2.0", "1.", ".1", "1.00", "1.01", "1.x", "1.-1", "1.+1", "1.1.1", "01", "+1", "1 .1",
            "1.١", "١"})
    void fromAttributes_refusesAnyOtherVersion(String version) {
        assertThatThrownBy(() -> CodecMetadataAttributeHandler.fromAttributes(
                metadataAttributes("v=" + version + ";c=gzip;e=base64;h=none;l=7")))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Unsupported codec version: " + version);
    }

    @Test
    void applyTo_writesAMinorVersionAsVersionOne() {
        Map<String, MessageAttributeValue> attributes = new HashMap<>();

        CodecMetadataAttributeHandler.fromAttributes(metadataAttributes("v=1.3;c=gzip;e=base64;h=none;l=7"))
                .applyTo(attributes);

        assertThat(attributes.get(CodecAttributes.META).stringValue()).isEqualTo("v=1;c=gzip;e=base64;h=none;l=7");
    }

    @ParameterizedTest
    @MethodSource("metadataPermutationCases")
    void fromAttributes_keyOrderAndWhitespacePermutations(
            String rawMetadata,
            CodecConfiguration expectedConfiguration,
            String expectedChecksumValue,
            String expectedCanonicalMetadata) {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(metadataAttributes(rawMetadata));

        assertThat(metadata.configuration()).isEqualTo(expectedConfiguration);
        assertThat(metadata.checksumValue()).isEqualTo(expectedChecksumValue);
        assertThat(formattedMetadata(metadata)).isEqualTo(expectedCanonicalMetadata);
    }

    @ParameterizedTest
    @MethodSource("unknownKeyToleranceCases")
    void fromAttributes_unknownKeysIgnored(
            String rawMetadata,
            CodecConfiguration expectedConfiguration,
            String expectedChecksumValue,
            String expectedCanonicalMetadata) {
        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.fromAttributes(metadataAttributes(rawMetadata));

        assertThat(metadata.configuration()).isEqualTo(expectedConfiguration);
        assertThat(metadata.checksumValue()).isEqualTo(expectedChecksumValue);
        assertThat(formattedMetadata(metadata)).isEqualTo(expectedCanonicalMetadata);
    }

    @ParameterizedTest
    @MethodSource("invalidMetadataCases")
    void fromAttributes_invalidMetadata(
            String rawMetadata,
            Class<? extends RuntimeException> expectedException,
            String expectedMessage) {
        assertThatThrownBy(() -> CodecMetadataAttributeHandler.fromAttributes(metadataAttributes(rawMetadata)))
                .isInstanceOf(expectedException)
                .hasMessage(expectedMessage);
    }

    @Test
    void forOutbound_disallowsNoOpMetadata() {
        CodecConfiguration configuration = new CodecConfiguration(
                CodecAttributes.VERSION_VALUE,
                CompressionAlgorithm.NONE,
                EncodingAlgorithm.NONE,
                ChecksumAlgorithm.NONE);

        assertThatThrownBy(() -> CodecMetadataAttributeHandler.forOutbound(
                configuration,
                "payload".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Codec metadata must enable compression, encoding or checksum");
    }

    @ParameterizedTest
    @EnumSource(value = EncodingAlgorithm.class, names = {"BASE64", "ASCII85"})
    void forOutbound_allowsEncodingOnlyMetadata(EncodingAlgorithm encodingAlgorithm) {
        CodecConfiguration configuration = new CodecConfiguration(
                CodecAttributes.VERSION_VALUE,
                CompressionAlgorithm.NONE,
                encodingAlgorithm,
                ChecksumAlgorithm.NONE);

        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.forOutbound(
                configuration,
                "payload".getBytes(StandardCharsets.UTF_8));

        assertThat(formattedMetadata(metadata))
                .isEqualTo("v=1;c=none;e=" + encodingAlgorithm.id() + ";h=none");
    }

    @Test
    void forOutbound_preservesExplicitAscii85WhenCompressed() {
        CodecConfiguration configuration = new CodecConfiguration(
                CodecAttributes.VERSION_VALUE,
                CompressionAlgorithm.GZIP,
                EncodingAlgorithm.ASCII85,
                ChecksumAlgorithm.NONE);

        CodecMetadataAttributeHandler metadata = CodecMetadataAttributeHandler.forOutbound(
                configuration,
                "payload".getBytes(StandardCharsets.UTF_8));

        assertThat(formattedMetadata(metadata))
                .isEqualTo("v=1;c=gzip;e=ascii85;h=none;l=7");
    }

    @Test
    @SuppressWarnings("deprecation") // exercises the overload kept for 0.5.x callers
    void forOutbound_ignoresTheRawLengthFlagAndAlwaysWritesIt() {
        byte[] payload = "payload".getBytes(StandardCharsets.UTF_8);
        CodecConfiguration gzip = new CodecConfiguration(
                CodecAttributes.VERSION_VALUE, CompressionAlgorithm.GZIP, EncodingAlgorithm.NONE, ChecksumAlgorithm.NONE);

        assertThat(formattedMetadata(CodecMetadataAttributeHandler.forOutbound(gzip, payload, false)))
                .isEqualTo("v=1;c=gzip;e=base64;h=none;l=7");
        assertThat(formattedMetadata(CodecMetadataAttributeHandler.forOutbound(gzip, payload, true)))
                .isEqualTo("v=1;c=gzip;e=base64;h=none;l=7");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void forOutbound_refusesAVersionReadersWouldRefuse(int version) {
        CodecConfiguration configuration = new CodecConfiguration(
                version, CompressionAlgorithm.GZIP, EncodingAlgorithm.BASE64, ChecksumAlgorithm.NONE);

        assertThatThrownBy(() -> CodecMetadataAttributeHandler.forOutbound(configuration, "payload".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Unsupported codec version: " + version);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    @SuppressWarnings("deprecation") // exercises the overload kept for 0.5.x callers, which wrote any version
    void forOutbound_deprecatedOverloadRefusesAVersionReadersWouldRefuse(int version) {
        CodecConfiguration configuration = new CodecConfiguration(
                version, CompressionAlgorithm.GZIP, EncodingAlgorithm.BASE64, ChecksumAlgorithm.NONE);

        assertThatThrownBy(() -> CodecMetadataAttributeHandler.forOutbound(
                configuration, "payload".getBytes(StandardCharsets.UTF_8), true))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Unsupported codec version: " + version);
    }

    private static Stream<Arguments> metadataCombinationCases() {
        return Arrays.stream(CompressionAlgorithm.values())
                .flatMap(compressionAlgorithm -> Arrays.stream(ChecksumAlgorithm.values())
                        .filter(checksumAlgorithm -> compressionAlgorithm != CompressionAlgorithm.NONE
                                || checksumAlgorithm != ChecksumAlgorithm.NONE)
                        .map(checksumAlgorithm -> {
                            String checksumValue = checksumAlgorithm == ChecksumAlgorithm.NONE
                                    ? null
                                    : "checksum-" + checksumAlgorithm.id();
                            EncodingAlgorithm expectedEncoding = compressionAlgorithm == CompressionAlgorithm.NONE
                                    ? EncodingAlgorithm.NONE
                                    : EncodingAlgorithm.BASE64;
                            String rawMetadata = "v=1;c=" + compressionAlgorithm.id()
                                    + ";e=" + expectedEncoding.id()
                                    + ";h=" + checksumAlgorithm.id()
                                    + (checksumValue == null ? "" : ";s=" + checksumValue)
                                    + ";l=12";
                            String expectedCanonicalMetadata = "v=1;c=" + compressionAlgorithm.id()
                                    + ";e=" + expectedEncoding.id()
                                    + ";h=" + checksumAlgorithm.id()
                                    + (checksumValue == null ? "" : ";s=" + checksumValue)
                                    + (compressionAlgorithm == CompressionAlgorithm.NONE ? "" : ";l=12");
                            return Arguments.of(
                                    rawMetadata,
                                    compressionAlgorithm,
                                    expectedEncoding,
                                    checksumAlgorithm,
                                    checksumValue,
                                    expectedCanonicalMetadata);
                        }));
    }

    private static Stream<Arguments> rawLengthCases() {
        CodecConfiguration md5Configuration = new CodecConfiguration(
                CodecAttributes.VERSION_VALUE,
                CompressionAlgorithm.NONE,
                EncodingAlgorithm.NONE,
                ChecksumAlgorithm.MD5);
        CodecConfiguration gzipConfiguration = new CodecConfiguration(
                CodecAttributes.VERSION_VALUE,
                CompressionAlgorithm.GZIP,
                EncodingAlgorithm.BASE64,
                ChecksumAlgorithm.NONE);
        return Stream.of(
                Arguments.of("v=1;c=none;e=none;h=md5;s=abc", md5Configuration, "abc", "v=1;c=none;e=none;h=md5;s=abc"),
                Arguments.of("v=1;c=none;e=none;h=md5;s=abc;l=", md5Configuration, "abc", "v=1;c=none;e=none;h=md5;s=abc"),
                Arguments.of("v=1;c=none;e=none;h=md5;s=abc;l=-1", md5Configuration, "abc", "v=1;c=none;e=none;h=md5;s=abc"),
                Arguments.of("v=1;c=none;e=none;h=md5;s=abc;l=abc", md5Configuration, "abc", "v=1;c=none;e=none;h=md5;s=abc"),
                Arguments.of("v=1;c=gzip;e=base64;h=none;l=0", gzipConfiguration, null, "v=1;c=gzip;e=base64;h=none;l=0"));
    }

    private static Stream<Arguments> metadataPermutationCases() {
        return Stream.of(
                Arguments.of(
                        "h=md5;s=abc;l=12;e=base64;c=gzip;v=1",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.GZIP,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.MD5),
                        "abc",
                        "v=1;c=gzip;e=base64;h=md5;s=abc;l=12"),
                Arguments.of(
                        "  V = 1 ; C = ZSTD ; E = BASE64 ; H = SHA256 ; S = q ; L = 5  ",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.ZSTD,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.SHA256),
                        "q",
                        "v=1;c=zstd;e=base64;h=sha256;s=q;l=5"),
                Arguments.of(
                        "l=9;;;h=none;;;e=base64;;;c=snappy;v=1;;",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.SNAPPY,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.NONE),
                        null,
                        "v=1;c=snappy;e=base64;h=none;l=9"),
                Arguments.of(
                        "v=1;e=none;h=md5;s=abc",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.NONE,
                                EncodingAlgorithm.NONE,
                                ChecksumAlgorithm.MD5),
                        "abc",
                        "v=1;c=none;e=none;h=md5;s=abc"),
                Arguments.of(
                        "v=1;c=gzip;e=base64;l=11",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.GZIP,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.NONE),
                        null,
                        "v=1;c=gzip;e=base64;h=none;l=11"),
                Arguments.of(
                        "v=1;c=none;e=base64;h=none",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.NONE,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.NONE),
                        null,
                        "v=1;c=none;e=base64;h=none"),
                Arguments.of(
                        "v=1;c=none;e=ascii85;h=md5;s=abc",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.NONE,
                                EncodingAlgorithm.ASCII85,
                                ChecksumAlgorithm.MD5),
                        "abc",
                        "v=1;c=none;e=ascii85;h=md5;s=abc"),
                Arguments.of(
                        "v=1;c=zstd;e=base64;h=none;l=5",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.ZSTD,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.NONE),
                        null,
                        "v=1;c=zstd;e=base64;h=none;l=5"),
                Arguments.of(
                        "v=1;c=gzip;e=ascii85;h=none;l=7",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.GZIP,
                                EncodingAlgorithm.ASCII85,
                                ChecksumAlgorithm.NONE),
                        null,
                        "v=1;c=gzip;e=ascii85;h=none;l=7"));
    }

    private static Stream<Arguments> unknownKeyToleranceCases() {
        return Stream.of(
                Arguments.of(
                        "v=1;c=gzip;e=base64;x=base64;h=md5;s=abc;l=12;y=ignored;extra=value",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.GZIP,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.MD5),
                        "abc",
                        "v=1;c=gzip;e=base64;h=md5;s=abc;l=12"),
                Arguments.of(
                        "v=1;c=none;e=none;h=md5;s=abc;future-flag=true",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.NONE,
                                EncodingAlgorithm.NONE,
                                ChecksumAlgorithm.MD5),
                        "abc",
                        "v=1;c=none;e=none;h=md5;s=abc"),
                Arguments.of(
                        "v=1;c=gzip;e=base64;h=none;l=3;future-flag=",
                        new CodecConfiguration(
                                CodecAttributes.VERSION_VALUE,
                                CompressionAlgorithm.GZIP,
                                EncodingAlgorithm.BASE64,
                                ChecksumAlgorithm.NONE),
                        null,
                        "v=1;c=gzip;e=base64;h=none;l=3"));
    }

    private static Stream<Arguments> invalidMetadataCases() {
        return Stream.of(
                Arguments.of(
                        "c=none;h=md5;s=abc",
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: v"),
                Arguments.of(
                        "v=1",
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: e"),
                Arguments.of(
                        "v=1;c=none;h=none",
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: e"),
                Arguments.of(
                        "v=1;c=none;h=none;s=abc",
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: e"),
                Arguments.of(
                        "v=1;l=12",
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: e"),
                Arguments.of(
                        "v=1;h=md5;s=abc",
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: e"),
                Arguments.of(
                        "v=1;c=zstd;h=none;l=5",
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: e"),
                Arguments.of(
                        "v=1;c=zstd;e=none;h=none;l=5",
                        UnsupportedCodecMetadataException.class,
                        "Unsupported codec metadata: v=1;c=zstd;e=none;h=none;l=5"),
                Arguments.of(
                        "v=1;c=none;e=base85;h=md5;s=abc",
                        UnsupportedAlgorithmException.class,
                        "Unsupported payload encoding: base85"),
                Arguments.of(
                        "v=1;c=;e=base64;h=none",
                        UnsupportedCodecMetadataException.class,
                        "Unsupported codec metadata: v=1;c=;e=base64;h=none"),
                Arguments.of(
                        "v=1;c=none;e=base64;h=none;s=abc",
                        ChecksumValidationException.class,
                        "Missing required checksum algorithm"));
    }

    private static Map<String, MessageAttributeValue> metadataAttributes(String rawMetadata) {
        return Map.of(
                CodecAttributes.META,
                MessageAttributeUtils.stringAttribute(rawMetadata));
    }

    private static String formattedMetadata(CodecMetadataAttributeHandler metadata) {
        Map<String, MessageAttributeValue> attributes = new HashMap<>();
        metadata.applyTo(attributes);
        return attributes.get(CodecAttributes.META).stringValue();
    }
}
