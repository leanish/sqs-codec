/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.reactivestreams.Publisher;

import com.github.luben.zstd.ZstdOutputStreamNoFinalizer;

import io.github.leanish.sqs.codec.algorithms.ChecksumAlgorithm;
import io.github.leanish.sqs.codec.algorithms.CompressionAlgorithm;
import io.github.leanish.sqs.codec.algorithms.CompressionLevel;
import io.github.leanish.sqs.codec.algorithms.EncodingAlgorithm;
import io.github.leanish.sqs.codec.algorithms.UnsupportedAlgorithmException;
import io.github.leanish.sqs.codec.algorithms.compression.CompressionException;
import io.github.leanish.sqs.codec.algorithms.compression.DecompressedPayloadTooLargeException;
import io.github.leanish.sqs.codec.algorithms.encoding.Ascii85PayloadCodec;
import io.github.leanish.sqs.codec.algorithms.encoding.Base64PayloadCodec;
import io.github.leanish.sqs.codec.algorithms.encoding.InvalidPayloadException;
import io.github.leanish.sqs.codec.attributes.ChecksumValidationException;
import io.github.leanish.sqs.codec.attributes.CodecAttributes;
import io.github.leanish.sqs.codec.attributes.CodecMetadataAttributeHandler;
import io.github.leanish.sqs.codec.attributes.MessageAttributeUtils;
import io.github.leanish.sqs.codec.attributes.UnsupportedCodecMetadataException;
import io.github.leanish.sqs.codec.testsupport.TestPayloads;
import software.amazon.awssdk.core.SdkRequest;
import software.amazon.awssdk.core.SdkResponse;
import software.amazon.awssdk.core.async.AsyncRequestBody;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.SdkHttpRequest;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

class SqsCodecInterceptorTest {

    private static final String PAYLOAD = "{\"value\":42}";
    /** Compressible enough that no algorithm falls back to {@code c=none}. */
    private static final String COMPRESSIBLE_PAYLOAD = PAYLOAD.repeat(50);

    @Test
    void modifyRequest_happyCase() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD)
                .withSkipCompressionWhenLarger(false);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of("shopId", MessageAttributeUtils.stringAttribute("shop-1")))
                .build();

        SdkRequest modified = interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(modified).isInstanceOf(SendMessageRequest.class);
        SendMessageRequest encoded = (SendMessageRequest) modified;
        assertThat(encoded.messageAttributes())
                .containsKeys(
                        CodecAttributes.META,
                        "shopId");
        String expectedChecksum = ChecksumAlgorithm.MD5.implementation().checksum(PAYLOAD.getBytes(StandardCharsets.UTF_8));
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=zstd;e=base64;h=md5;s=" + expectedChecksum + ";l=12");
        assertThat(encoded.messageBody())
                .isNotEqualTo(PAYLOAD);
        Codec codec = new Codec(CompressionAlgorithm.ZSTD);
        assertThat(new String(codec.decode(encoded.messageBody().getBytes(StandardCharsets.UTF_8), Integer.MAX_VALUE), StandardCharsets.UTF_8))
                .isEqualTo(PAYLOAD);
    }

    @Test
    void modifyRequest_prefersOriginalPayloadWhenCompressedPayloadIsLarger() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(encoded.messageBody())
                .isEqualTo(PAYLOAD);
        String expectedChecksum = ChecksumAlgorithm.MD5.implementation().checksum(PAYLOAD.getBytes(StandardCharsets.UTF_8));
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=none;e=none;h=md5;s=" + expectedChecksum);
        assertThat(encoded.messageAttributes())
                .containsOnlyKeys(CodecAttributes.META);
    }

    @Test
    void modifyRequest_prefersOriginalPayloadWhenCompressedPayloadHasEqualSize() {
        String payload = payloadWithEqualEncodedLengthForGzip();
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(payload)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(encoded.messageBody()).isEqualTo(payload);
        String expectedChecksum = ChecksumAlgorithm.MD5.implementation().checksum(payloadBytes);
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=none;e=none;h=md5;s=" + expectedChecksum);
    }

    @Test
    void modifyRequest_includesRawLengthMetadataWithoutChecksum() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .withSkipCompressionWhenLarger(false);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(encoded.messageAttributes())
                .containsKey(CodecAttributes.META);
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=zstd;e=base64;h=none;l=12");
    }

    @Test
    void modifyRequest_keepsCompressedPayloadWhenItIsSmaller() {
        String compressiblePayload = "a".repeat(2048);
        int payloadLength = compressiblePayload.getBytes(StandardCharsets.UTF_8).length;
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(compressiblePayload)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        String expectedChecksum = ChecksumAlgorithm.MD5.implementation().checksum(compressiblePayload.getBytes(StandardCharsets.UTF_8));
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=zstd;e=base64;h=md5;s=" + expectedChecksum + ";l=" + payloadLength);
        assertThat(encoded.messageBody()).isNotEqualTo(compressiblePayload);
        Codec codec = new Codec(CompressionAlgorithm.ZSTD);
        assertThat(new String(codec.decode(encoded.messageBody().getBytes(StandardCharsets.UTF_8), Integer.MAX_VALUE), StandardCharsets.UTF_8))
                .isEqualTo(compressiblePayload);
    }

    @ParameterizedTest
    @MethodSource("configurableCompressionAlgorithms")
    void modifyRequest_usesConfiguredCompressionLevel(CompressionAlgorithm compressionAlgorithm) {
        String payload = TestPayloads.levelSensitivePayload();
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        byte[] minimumEncodedPayload = new Codec(compressionAlgorithm, CompressionLevel.MINIMUM)
                .encode(payloadBytes);
        byte[] maximumEncodedPayload = new Codec(compressionAlgorithm, CompressionLevel.MAXIMUM)
                .encode(payloadBytes);
        SqsCodecInterceptor minimumInterceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(compressionAlgorithm)
                .withCompressionLevel(CompressionLevel.MINIMUM)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .withSkipCompressionWhenLarger(false);
        SqsCodecInterceptor maximumInterceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(compressionAlgorithm)
                .withCompressionLevel(CompressionLevel.MAXIMUM)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .withSkipCompressionWhenLarger(false);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(payload)
                .build();

        SendMessageRequest minimumEncoded = (SendMessageRequest) minimumInterceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());
        SendMessageRequest maximumEncoded = (SendMessageRequest) maximumInterceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(minimumEncoded.messageBody())
                .isEqualTo(new String(minimumEncodedPayload, StandardCharsets.UTF_8));
        assertThat(maximumEncoded.messageBody())
                .isEqualTo(new String(maximumEncodedPayload, StandardCharsets.UTF_8));
        assertThat(minimumEncoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=" + compressionAlgorithm.id() + ";e=base64;h=none;l=" + payloadBytes.length);
        assertThat(maximumEncoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=" + compressionAlgorithm.id() + ";e=base64;h=none;l=" + payloadBytes.length);
    }

    @ParameterizedTest
    @MethodSource("configurableCompressionAlgorithms")
    void defaultInterceptor_leavesCompressionLevelUnset(CompressionAlgorithm compressionAlgorithm) {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(compressionAlgorithm)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .withSkipCompressionWhenLarger(false);
        String payload = TestPayloads.levelSensitivePayload();
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(payload)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(encoded.messageBody())
                .isEqualTo(new String(new Codec(compressionAlgorithm).encode(payloadBytes), StandardCharsets.UTF_8));
    }

    @Test
    void withCompressionLevel_rejectsUnsupportedAlgorithm() {
        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withCompressionLevel(CompressionLevel.HIGH))
                .isInstanceOf(UnsupportedAlgorithmException.class)
                .hasMessage("Compression level HIGH is not supported for compression algorithm none");
    }

    @Test
    void withCompressionAlgorithm_rejectsUnsupportedAlgorithmWhenCompressionLevelIsAlreadyConfigured() {
        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP)
                .withCompressionLevel(CompressionLevel.HIGH)
                .withCompressionAlgorithm(CompressionAlgorithm.SNAPPY))
                .isInstanceOf(UnsupportedAlgorithmException.class)
                .hasMessage("Compression level HIGH is not supported for compression algorithm snappy");
    }

    @ParameterizedTest
    @MethodSource("configurableCompressionAlgorithms")
    void withoutCompressionLevel_clearsConfiguredCompressionLevel(CompressionAlgorithm compressionAlgorithm) {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(compressionAlgorithm)
                .withCompressionLevel(CompressionLevel.MAXIMUM)
                .withoutCompressionLevel()
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .withSkipCompressionWhenLarger(false);
        String payload = TestPayloads.levelSensitivePayload();
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(payload)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(encoded.messageBody())
                .isEqualTo(new String(new Codec(compressionAlgorithm).encode(payloadBytes), StandardCharsets.UTF_8));
    }

    @Test
    void modifyRequest_sendsAnAlreadyEncodedMessageUnchanged() {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute(
                                "v=1;c=none;e=none;h=md5;s="
                                        + ChecksumAlgorithm.MD5.implementation().checksum(payloadBytes)
                                        + ";l=12")))
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor();

        SdkRequest modified = interceptor.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(modified)
                .isSameAs(request);
    }

    @ParameterizedTest
    @EnumSource(value = EncodingAlgorithm.class, names = {"BASE64", "ASCII85"})
    void modifyRequest_explicitEncodingWithoutCompression(EncodingAlgorithm encodingAlgorithm) {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.NONE)
                .withEncodingAlgorithm(encodingAlgorithm)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(encoded.messageBody()).isEqualTo(encodedPlainPayload(PAYLOAD, encodingAlgorithm));
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=none;e=" + encodingAlgorithm.id() + ";h=none");
    }

    @Test
    void modifyRequest_preservesExplicitAscii85WhenCompressionIsEnabled() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP)
                .withEncodingAlgorithm(EncodingAlgorithm.ASCII85)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .withSkipCompressionWhenLarger(false);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        assertThat(encoded.messageBody()).isNotEqualTo(PAYLOAD);
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=gzip;e=ascii85;h=none;l=12");
        Codec codec = new Codec(CompressionAlgorithm.GZIP, EncodingAlgorithm.ASCII85);
        assertThat(new String(codec.decode(encoded.messageBody().getBytes(StandardCharsets.UTF_8), Integer.MAX_VALUE), StandardCharsets.UTF_8))
                .isEqualTo(PAYLOAD);
    }

    @Test
    void modifyRequest_preservesExplicitAscii85WhenCompressionLevelIsConfigured() {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP)
                .withCompressionLevel(CompressionLevel.HIGH)
                .withEncodingAlgorithm(EncodingAlgorithm.ASCII85)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .withSkipCompressionWhenLarger(false);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        Codec codec = new Codec(CompressionAlgorithm.GZIP, CompressionLevel.HIGH, EncodingAlgorithm.ASCII85);
        assertThat(encoded.messageBody())
                .isEqualTo(new String(codec.encode(payloadBytes), StandardCharsets.UTF_8));
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=gzip;e=ascii85;h=none;l=12");
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_missingChecksum() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=md5;l=12")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOfSatisfying(ChecksumValidationException.class, exception -> {
                    assertThat(exception.detail()).isEqualTo(CodecAttributes.META_CHECKSUM_VALUE_KEY);
                })
                .hasMessage("Missing required codec metadata key: " + CodecAttributes.META_CHECKSUM_VALUE_KEY);
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_checksumMismatch() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=md5;s=bad;l=12")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(ChecksumValidationException.class)
                .hasMessage("Payload checksum mismatch");
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_checksumPresentYetNoAlgorithm() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=none;s=bad;l=12")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Codec metadata must enable compression, encoding or checksum");
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_blankChecksumYetNoAlgorithm() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=none;s=;l=12")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Codec metadata must enable compression, encoding or checksum");
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_invalidEncodedBody() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=zstd;e=base64;h=none;l=12")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid base64 payload");
    }

    @ParameterizedTest
    @MethodSource("invalidCompressedPayloadCases")
    void modifyRequest_alreadyPresentAttributes_invalidCompressedPayload(
            CompressionAlgorithm compressionAlgorithm,
            String encodedPayload,
            String rawLength,
            String expectedMessage) {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(encodedPayload)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=" + compressionAlgorithm.id() + ";e=base64;h=none" + rawLength)))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(CompressionException.class)
                .hasMessage(expectedMessage);
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_rawLengthMismatchIgnored() {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute(
                                "v=1;c=none;e=none;h=md5;s="
                                        + ChecksumAlgorithm.MD5.implementation().checksum(payloadBytes)
                                        + ";l="
                                        + (payloadBytes.length + 1))))
                .build();

        SendMessageRequest encoded = (SendMessageRequest) SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(encoded).isSameAs(request);
    }

    @Test
    void modifyRequest_invalidConfiguration() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=3;c=none;e=none;h=md5")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Unsupported codec version: 3");
    }

    @Test
    void modifyRequest_missingVersionInConfiguration() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("c=zstd;e=base64;h=none;l=12")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Missing required codec metadata key: v");
    }

    @Test
    void modifyRequest_noOpMetadataConfiguration() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=none")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Codec metadata must enable compression, encoding or checksum");
    }

    @Test
    void modifyRequest_blankConfigurationAttribute() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute(" ")))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Unsupported codec metadata:  ");
    }

    @Test
    void modifyRequest_explicitCompression() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD)
                .withChecksumAlgorithm(ChecksumAlgorithm.MD5)
                .withSkipCompressionWhenLarger(false);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SdkRequest modified = interceptor.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        SendMessageRequest encoded = (SendMessageRequest) modified;
        String expectedChecksum = ChecksumAlgorithm.MD5.implementation().checksum(PAYLOAD.getBytes(StandardCharsets.UTF_8));
        assertThat(encoded.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=zstd;e=base64;h=md5;s=" + expectedChecksum + ";l=12");
    }

    @Test
    void modifyRequest_unknownRequests() {
        SdkRequest request = Mockito.mock(SdkRequest.class);

        SdkRequest modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(modified)
                .isSameAs(request);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("receiveMessageAttributeCases")
    void modifyRequest_receiveMessageAttributes(
            String scenario,
            List<String> attributeNames,
            boolean expectSameInstance,
            List<String> expectedAttributeNames) {
        ReceiveMessageRequest request = ReceiveMessageRequest.builder()
                .queueUrl("queue")
                .messageAttributeNames(attributeNames)
                .build();

        SdkRequest modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        if (expectSameInstance) {
            assertThat(modified).isSameAs(request);
        }
        assertThat(modified).isInstanceOf(ReceiveMessageRequest.class);
        ReceiveMessageRequest updated = (ReceiveMessageRequest) modified;
        assertThat(updated.messageAttributeNames())
                .containsExactlyInAnyOrderElementsOf(expectedAttributeNames);
    }

    @Test
    void modifyRequest_noChecksum() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(encoded.messageBody()).isEqualTo(PAYLOAD);
        assertThat(encoded.messageAttributes()).isEmpty();
    }

    @Test
    void modifyRequest_skippedCompressionWithoutChecksumOmitsMetadata() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest encoded = (SendMessageRequest) interceptor.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(encoded.messageBody()).isEqualTo(PAYLOAD);
        assertThat(encoded.messageAttributes()).isEmpty();
    }

    @Test
    void modifyRequest_attributeLimitNotExceededAtOneHundredTotal() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(customAttributes(99))
                .build();

        SdkRequest modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(((SendMessageRequest) modified).messageAttributes())
                .hasSize(100)
                .containsKey(CodecAttributes.META);
    }

    @Test
    void modifyRequest_attributeLimitExceeded() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(customAttributes(100))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(CodecException.class)
                .hasMessageContaining("SQS supports at most 100 message attributes")
                .hasMessageContaining("request has 101")
                .hasMessageContaining("reduce custom attributes");
    }

    @Test
    void modifyRequest_withoutMetadata_attributeLimitNotExceededAtOneHundredCustom() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(customAttributes(100))
                .build();

        SdkRequest modified = SqsCodecInterceptor.defaultInterceptor()
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(((SendMessageRequest) modified).messageAttributes())
                .isEqualTo(request.messageAttributes());
    }

    @Test
    void modifyRequest_withoutMetadata_attributeLimitExceeded() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(customAttributes(101))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE)
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(CodecException.class)
                .hasMessageContaining("SQS supports at most 100 message attributes")
                .hasMessageContaining("request has 101");
    }

    @Test
    void modifyRequest_batch_attributeLimitAppliesToEachEntry() {
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(batchEntryWithCustomAttributes("first", 99), batchEntryWithCustomAttributes("second", 99))
                .build();

        SdkRequest modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(((SendMessageBatchRequest) modified).entries())
                .hasSize(2)
                .allSatisfy(entry -> assertThat(entry.messageAttributes())
                        .hasSize(100)
                        .containsKey(CodecAttributes.META));
    }

    @Test
    void modifyRequest_batch_attributeLimitExceededByOneEntry() {
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(batchEntryWithCustomAttributes("first", 99), batchEntryWithCustomAttributes("second", 100))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(CodecException.class)
                .hasMessageContaining("SQS supports at most 100 message attributes")
                .hasMessageContaining("request has 101");
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_attributeLimitNotExceededAtOneHundredTotal() {
        byte[] payload = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        // Compressed, so encoding it again with the default interceptor would change its metadata.
        Map<String, MessageAttributeValue> attributes = customAttributes(99);
        attributes.putAll(codecAttributes(payload, CompressionAlgorithm.ZSTD, ChecksumAlgorithm.MD5));
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(new String(new Codec(CompressionAlgorithm.ZSTD).encode(payload), StandardCharsets.UTF_8))
                .messageAttributes(attributes)
                .build();

        SdkRequest modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(request.messageAttributes()).hasSize(100);
        assertThat(modified).isEqualTo(request);
    }

    @Test
    void modifyRequest_alreadyPresentAttributes_attributeLimitExceeded() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .messageAttributes(preEncodedAttributesWithCustomAttributes(100))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(CodecException.class)
                .hasMessageContaining("SQS supports at most 100 message attributes")
                .hasMessageContaining("request has 101");
    }

    @Test
    void modifyRequest_batch_alreadyPresentAttributes_attributeLimitNotExceededAtOneHundredTotal() {
        byte[] payload = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        // Compressed, so encoding it again with the default interceptor would change its metadata.
        Map<String, MessageAttributeValue> attributes = customAttributes(99);
        attributes.putAll(codecAttributes(payload, CompressionAlgorithm.ZSTD, ChecksumAlgorithm.MD5));
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(SendMessageBatchRequestEntry.builder()
                        .id("pre-encoded")
                        .messageBody(new String(new Codec(CompressionAlgorithm.ZSTD).encode(payload), StandardCharsets.UTF_8))
                        .messageAttributes(attributes)
                        .build())
                .build();

        SdkRequest modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(request.entries().get(0).messageAttributes()).hasSize(100);
        assertThat(modified).isEqualTo(request);
    }

    @Test
    void modifyRequest_batch_alreadyPresentAttributes_attributeLimitExceeded() {
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(SendMessageBatchRequestEntry.builder()
                        .id("pre-encoded")
                        .messageBody(PAYLOAD)
                        .messageAttributes(preEncodedAttributesWithCustomAttributes(100))
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(CodecException.class)
                .hasMessageContaining("SQS supports at most 100 message attributes")
                .hasMessageContaining("request has 101");
    }

    @Test
    void modifyRequest_batch_alreadyPresentAttributes_checksumMismatch() {
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(SendMessageBatchRequestEntry.builder()
                        .id("pre-encoded")
                        .messageBody(PAYLOAD)
                        .messageAttributes(Map.of(
                                CodecAttributes.META,
                                MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=md5;s=bad;l=12")))
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(ChecksumValidationException.class)
                .hasMessage("Payload checksum mismatch");
    }

    @Test
    void modifyRequest_batch() {
        String skippedPayload = "skip";
        byte[] skippedPayloadBytes = skippedPayload.getBytes(StandardCharsets.UTF_8);
        Codec skippedCodec = new Codec(CompressionAlgorithm.ZSTD);
        String skippedBody = new String(skippedCodec.encode(skippedPayloadBytes), StandardCharsets.UTF_8);

        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(
                        SendMessageBatchRequestEntry.builder()
                                .id("encoded")
                                .messageBody(PAYLOAD)
                                .messageAttributes(Map.of("shopId", MessageAttributeUtils.stringAttribute("shop-1")))
                                .build(),
                        SendMessageBatchRequestEntry.builder()
                                .id("skipped")
                                .messageBody(skippedBody)
                                .messageAttributes(Map.of(
                                        CodecAttributes.META,
                                        MessageAttributeUtils.stringAttribute(
                                                "v=1;c=zstd;e=base64;h=md5;s="
                                                        + ChecksumAlgorithm.MD5.implementation().checksum(skippedPayloadBytes)
                                                        + ";l=4")))
                                .build())
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD)
                .withSkipCompressionWhenLarger(false);

        SdkRequest modified = interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());

        SendMessageBatchRequest encoded = (SendMessageBatchRequest) modified;
        SendMessageBatchRequestEntry encodedEntry = encoded.entries().stream()
                .filter(entry -> "encoded".equals(entry.id()))
                .findFirst()
                .orElseThrow();
        SendMessageBatchRequestEntry skippedEntry = encoded.entries().stream()
                .filter(entry -> "skipped".equals(entry.id()))
                .findFirst()
                .orElseThrow();

        assertThat(encodedEntry.messageAttributes())
                .containsKeys(CodecAttributes.META);
        assertThat(encodedEntry.messageBody()).isNotEqualTo(PAYLOAD);
        Codec codec = new Codec(CompressionAlgorithm.ZSTD);
        assertThat(new String(codec.decode(encodedEntry.messageBody().getBytes(StandardCharsets.UTF_8), Integer.MAX_VALUE), StandardCharsets.UTF_8))
                .isEqualTo(PAYLOAD);
        assertThat(skippedEntry)
                .isSameAs(request.entries().get(1));
    }

    @Test
    void modifyRequest_batch_prefersOriginalPayloadPerEntryWhenCompressedPayloadIsLarger() {
        String compressiblePayload = "a".repeat(2048);
        byte[] compressiblePayloadBytes = compressiblePayload.getBytes(StandardCharsets.UTF_8);
        byte[] incompressiblePayloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(
                        SendMessageBatchRequestEntry.builder()
                                .id("incompressible")
                                .messageBody(PAYLOAD)
                                .build(),
                        SendMessageBatchRequestEntry.builder()
                                .id("compressible")
                                .messageBody(compressiblePayload)
                                .build())
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD);

        SendMessageBatchRequest encoded = (SendMessageBatchRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());
        SendMessageBatchRequestEntry incompressibleEntry = encoded.entries().stream()
                .filter(entry -> "incompressible".equals(entry.id()))
                .findFirst()
                .orElseThrow();
        SendMessageBatchRequestEntry compressibleEntry = encoded.entries().stream()
                .filter(entry -> "compressible".equals(entry.id()))
                .findFirst()
                .orElseThrow();

        String incompressibleChecksum = ChecksumAlgorithm.MD5.implementation().checksum(incompressiblePayloadBytes);
        assertThat(incompressibleEntry.messageBody()).isEqualTo(PAYLOAD);
        assertThat(incompressibleEntry.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=none;e=none;h=md5;s=" + incompressibleChecksum);

        String compressibleChecksum = ChecksumAlgorithm.MD5.implementation().checksum(compressiblePayloadBytes);
        assertThat(compressibleEntry.messageBody()).isNotEqualTo(compressiblePayload);
        assertThat(compressibleEntry.messageAttributes().get(CodecAttributes.META).stringValue())
                .isEqualTo("v=1;c=zstd;e=base64;h=md5;s=" + compressibleChecksum + ";l=" + compressiblePayloadBytes.length);
        Codec codec = new Codec(CompressionAlgorithm.ZSTD);
        assertThat(new String(codec.decode(compressibleEntry.messageBody().getBytes(StandardCharsets.UTF_8), Integer.MAX_VALUE), StandardCharsets.UTF_8))
                .isEqualTo(compressiblePayload);
    }

    @ParameterizedTest(name = "message={0}, interceptor={1}")
    @MethodSource("codecConfigurationPairs")
    void modifyResponse_codecConfigurationPairs(
            CompressionAlgorithm messageCompression,
            CompressionAlgorithm interceptorCompression) {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        Codec codec = new Codec(messageCompression);
        String encodedBody = new String(codec.encode(payloadBytes), StandardCharsets.UTF_8);
        Map<String, MessageAttributeValue> attributes = codecAttributes(
                payloadBytes,
                messageCompression,
                ChecksumAlgorithm.NONE);
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(interceptorCompression)
                .withChecksumAlgorithm(ChecksumAlgorithm.SHA256);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) interceptor.modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages())
                .hasSize(1);
        assertThat(decoded.messages().get(0).body())
                .isEqualTo(PAYLOAD);
    }

    @ParameterizedTest(name = "message={0}, interceptor={1}")
    @MethodSource("checksumConfigurationPairs")
    void modifyResponse_checksumConfigurationPairs(
            ChecksumAlgorithm messageChecksum,
            ChecksumAlgorithm interceptorChecksum) {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        Codec codec = new Codec(CompressionAlgorithm.ZSTD);
        String encodedBody = new String(codec.encode(payloadBytes), StandardCharsets.UTF_8);
        Map<String, MessageAttributeValue> attributes = codecAttributes(
                payloadBytes,
                CompressionAlgorithm.ZSTD,
                messageChecksum);
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP)
                .withChecksumAlgorithm(interceptorChecksum);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) interceptor.modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages())
                .hasSize(1);
        assertThat(decoded.messages().get(0).body())
                .isEqualTo(PAYLOAD);
    }

    @ParameterizedTest
    @MethodSource("checksumAlgorithms")
    void modifyResponse_missingCompressionAttribute(ChecksumAlgorithm checksumAlgorithm) {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        Map<String, MessageAttributeValue> attributes = new HashMap<>();
        attributes.put(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute(
                                "v=1;e=none;h=" + checksumAlgorithm.id()
                                        + ";l=12;s="
                                        + checksumAlgorithm.implementation().checksum(payloadBytes)));
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(PAYLOAD)
                        .messageAttributes(attributes)
                        .build())
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withChecksumAlgorithm(otherChecksumAlgorithm(checksumAlgorithm));

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) interceptor.modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body())
                .isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_multipleMessages() {
        Codec codec = new Codec(CompressionAlgorithm.GZIP);
        String encodedBody = new String(codec.encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        Message encodedMessage = Message.builder()
                .body(encodedBody)
                .messageAttributes(codecAttributes(
                        PAYLOAD.getBytes(StandardCharsets.UTF_8),
                        CompressionAlgorithm.GZIP,
                        ChecksumAlgorithm.MD5))
                .build();
        Message plainMessage = Message.builder()
                .body("plain")
                .build();
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(encodedMessage, plainMessage)
                .build();

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages())
                .hasSize(2);
        assertThat(decoded.messages().get(0).body())
                .isEqualTo(PAYLOAD);
        assertThat(decoded.messages().get(1))
                .isSameAs(plainMessage);
    }

    @Test
    void modifyResponse_leavesMessagesQueuedBeforeTheCodecUnchanged() {
        Message message = Message.builder()
                .body(PAYLOAD)
                .build();
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(message)
                .build();

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0))
                .isSameAs(message);
        assertThat(decoded.messages().get(0).body())
                .isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_unknownMetadataKeyWithoutCompressionLeavesBodyAsIs() {
        String encodedBody = new String(
                Base64PayloadCodec.instance().encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
        byte[] encodedBodyBytes = encodedBody.getBytes(StandardCharsets.UTF_8);
        Message message = Message.builder()
                .body(encodedBody)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute(
                                "v=1;c=none;e=none;x=base64;h=md5;s="
                                        + ChecksumAlgorithm.MD5.implementation().checksum(encodedBodyBytes))))
                .build();
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(message)
                .build();

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0)).isSameAs(message);
        assertThat(decoded.messages().get(0).body()).isEqualTo(encodedBody);
    }

    @ParameterizedTest
    @EnumSource(value = EncodingAlgorithm.class, names = {"BASE64", "ASCII85"})
    void modifyResponse_encodingOnlyPayload(EncodingAlgorithm encodingAlgorithm) {
        Codec codec = new Codec(CompressionAlgorithm.NONE, encodingAlgorithm);
        String encodedBody = new String(codec.encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        Message message = Message.builder()
                .body(encodedBody)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=" + encodingAlgorithm.id() + ";h=none")))
                .build();
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(message)
                .build();

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_encodingOnlyPayload() {
        Codec codec = new Codec(CompressionAlgorithm.NONE, EncodingAlgorithm.BASE64);
        String encodedBody = new String(codec.encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        Message message = Message.builder()
                .body(encodedBody)
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=base64;h=none")))
                .build();
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(message)
                .build();

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_noMessages() {
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(List.of())
                .build();

        SdkResponse modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(modified)
                .isSameAs(response);
    }

    @Test
    void modifyResponse_emptyResponses() {
        SdkResponse response = Mockito.mock(SdkResponse.class);

        SdkResponse modified = SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(modified)
                .isSameAs(response);
    }

    @Test
    void modifyResponse_disabledChecksum() {
        Codec codec = new Codec(CompressionAlgorithm.ZSTD);
        String encodedBody = new String(codec.encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        Map<String, MessageAttributeValue> attributes = codecAttributes(
                PAYLOAD.getBytes(StandardCharsets.UTF_8),
                CompressionAlgorithm.ZSTD,
                ChecksumAlgorithm.NONE);
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD)
                .withChecksumAlgorithm(ChecksumAlgorithm.NONE);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) interceptor.modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body())
                .isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_noneAlgorithmYetPresentChecksum() {
        Codec codec = new Codec(CompressionAlgorithm.NONE);
        String encodedBody = new String(codec.encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        Map<String, MessageAttributeValue> attributes = codecAttributes(
                PAYLOAD.getBytes(StandardCharsets.UTF_8),
                CompressionAlgorithm.NONE,
                ChecksumAlgorithm.MD5);
        attributes.put(CodecAttributes.META,
                MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=none;s=bad;l=12"));
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Codec metadata must enable compression, encoding or checksum");
    }

    @Test
    void modifyResponse_caseInsensitiveAlgorithm() {
        Codec codec = new Codec(CompressionAlgorithm.GZIP);
        String encodedBody = new String(codec.encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        Map<String, MessageAttributeValue> attributes = new HashMap<>();
        attributes.put(CodecAttributes.META,
                MessageAttributeUtils.stringAttribute(
                        "V=1;C=GZIP;E=BASE64;H=MD5;L=12;S="
                                + ChecksumAlgorithm.MD5.implementation().checksum(PAYLOAD.getBytes(StandardCharsets.UTF_8))));
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @ParameterizedTest
    @MethodSource("defaultedAttributeCases")
    void modifyResponse_missingCodecAttributes(
            Map<String, MessageAttributeValue> attributes,
            CompressionAlgorithm compressionAlgorithm) {
        Codec codec = new Codec(compressionAlgorithm);
        String encodedBody = new String(codec.encode(PAYLOAD.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @ParameterizedTest
    @MethodSource("unsupportedAttributeCases")
    void modifyResponse_unsupportedAttributes(
            Map<String, MessageAttributeValue> attributes,
            Class<? extends CodecException> expectedException,
            String expectedMessage) {
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(PAYLOAD)
                        .messageAttributes(attributes)
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOf(expectedException)
                .hasMessage(expectedMessage);
    }

    @Test
    void modifyResponse_blankConfigurationAttribute() {
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(PAYLOAD)
                        .messageAttributes(Map.of(
                                CodecAttributes.META,
                                MessageAttributeUtils.stringAttribute(" ")))
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Unsupported codec metadata:  ");
    }

    @Test
    void modifyResponse_missingChecksum() {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        String encodedBody = PAYLOAD;
        Map<String, MessageAttributeValue> attributes = Map.of(
                CodecAttributes.META,
                MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=md5;l=" + payloadBytes.length));
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOfSatisfying(ChecksumValidationException.class, exception -> {
                    assertThat(exception.detail()).isEqualTo(CodecAttributes.META_CHECKSUM_VALUE_KEY);
                })
                .hasMessage("Missing required codec metadata key: " + CodecAttributes.META_CHECKSUM_VALUE_KEY);
    }

    @Test
    void modifyResponse_blankChecksum() {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        Map<String, MessageAttributeValue> attributes = Map.of(
                CodecAttributes.META,
                MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=md5;s=;l=" + payloadBytes.length));
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(PAYLOAD)
                        .messageAttributes(attributes)
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOfSatisfying(ChecksumValidationException.class, exception -> {
                    assertThat(exception.detail()).isEqualTo(CodecAttributes.META_CHECKSUM_VALUE_KEY);
                })
                .hasMessage("Missing required codec metadata key: " + CodecAttributes.META_CHECKSUM_VALUE_KEY);
    }

    @Test
    void modifyResponse_checksumMismatch() {
        byte[] payloadBytes = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        String encodedBody = PAYLOAD;
        Map<String, MessageAttributeValue> attributes = Map.of(
                CodecAttributes.META,
                MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=md5;s=bad;l=" + payloadBytes.length));
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedBody)
                        .messageAttributes(attributes)
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOf(ChecksumValidationException.class)
                .hasMessage("Payload checksum mismatch");
    }

    @Test
    void modifyResponse_invalidBase64Payload() {
        Map<String, MessageAttributeValue> attributes = codecAttributes(
                PAYLOAD.getBytes(StandardCharsets.UTF_8),
                CompressionAlgorithm.ZSTD,
                ChecksumAlgorithm.MD5);
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body("!!")
                        .messageAttributes(attributes)
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Invalid base64 payload");
    }

    @ParameterizedTest
    @MethodSource("invalidCompressedPayloadCases")
    void modifyResponse_invalidCompressedPayload(
            CompressionAlgorithm compressionAlgorithm,
            String encodedPayload,
            String rawLength,
            String expectedMessage) {
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(encodedPayload)
                        .messageAttributes(Map.of(
                                CodecAttributes.META,
                                MessageAttributeUtils.stringAttribute("v=1;c=" + compressionAlgorithm.id() + ";e=base64;h=none" + rawLength)))
                        .build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().modifyResponse(
                new ModifyResponseContext(response),
                new ExecutionAttributes()))
                .isInstanceOf(CompressionException.class)
                .hasMessage(expectedMessage);
    }

    @Test
    void defaultInterceptor_isOneSharedInstanceThatWithersLeaveUnchanged() {
        SqsCodecInterceptor derived = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(PAYLOAD)
                .build();

        SendMessageRequest sent = (SendMessageRequest) SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(SqsCodecInterceptor.defaultInterceptor()).isSameAs(SqsCodecInterceptor.defaultInterceptor());
        assertThat(derived).isNotSameAs(SqsCodecInterceptor.defaultInterceptor());
        assertThat(sent.messageAttributes().get(CodecAttributes.META).stringValue()).startsWith("v=1;c=none;e=none;h=md5;");
    }

    @Test
    void defaultInterceptor_limitsDecodedPayloadsTo16MiB() {
        assertThat(SqsCodecInterceptor.DEFAULT_MAX_DECODED_PAYLOAD_BYTES).isEqualTo(16 * 1024 * 1024);
        String body = Base64PayloadCodec.instance().encodeToString(
                CompressionAlgorithm.GZIP.implementation().compress(new byte[16 * 1024 * 1024 + 1]));
        ReceiveMessageResponse response = receivedWith(body, "v=1;c=gzip;e=base64;h=none;l=" + (16 * 1024 * 1024 + 1));

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Decompressed payload with gzip exceeds 16777216 bytes");
    }

    @Test
    void modifyResponse_snappyDeclaringMoreThanTheLimitIsRefusedBeforeDecompressing() {
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(
                compressedBody(CompressionAlgorithm.SNAPPY, PAYLOAD),
                "v=1;c=snappy;e=base64;h=none;l=" + length);

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(length - 1)
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Payload with snappy declares " + length + " decoded bytes, over the " + (length - 1) + "-byte limit");
    }

    @Test
    void withMaxDecodedPayloadBytes_rejectsZeroAndNegative() {
        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().withMaxDecodedPayloadBytes(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("maxDecodedPayloadBytes must be positive: 0");
        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor().withMaxDecodedPayloadBytes(-1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void withMaxDecodedPayloadBytes_returnsTheSameInstanceForAnUnchangedLimitAndAppliesANewOne() {
        SqsCodecInterceptor gzip = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP);
        SqsCodecInterceptor limited = gzip.withMaxDecodedPayloadBytes(MULTIBYTE_BODY_BYTES - 1);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(MULTIBYTE_BODY)
                .build();

        assertThat(gzip.withMaxDecodedPayloadBytes(SqsCodecInterceptor.DEFAULT_MAX_DECODED_PAYLOAD_BYTES)).isSameAs(gzip);
        assertThat(limited).isNotSameAs(gzip);
        assertThatThrownBy(() -> limited.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class);
    }

    @Test
    void modifyResponse_checksumOnlyBodyIsNotBoundedByTheLimit() {
        String body = "hello";
        String checksum = ChecksumAlgorithm.MD5.implementation().checksum(body.getBytes(StandardCharsets.UTF_8));
        ReceiveMessageResponse response = receivedWith(body, "v=1;c=none;e=none;h=md5;s=" + checksum);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(4)
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(body);
    }

    @Test
    void modifyResponse_encodedUncompressedBodyOverTheLimitIsRefused() {
        ReceiveMessageResponse response = receivedWith(
                Base64PayloadCodec.instance().encodeToString("hello".getBytes(StandardCharsets.UTF_8)),
                "v=1;c=none;e=base64;h=none");

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(4)
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Decompressed payload with none exceeds 4 bytes");
    }

    // 300 characters, 600 UTF-8 bytes: the limit applies to bytes, not characters.
    private static final String MULTIBYTE_BODY = "é".repeat(300);
    private static final int MULTIBYTE_BODY_BYTES = 600;

    static Stream<Arguments> decodingOutboundConfigurations() {
        SqsCodecInterceptor defaults = SqsCodecInterceptor.defaultInterceptor();
        return Stream.of(
                Arguments.of(defaults.withCompressionAlgorithm(CompressionAlgorithm.GZIP), "v=1;c=gzip;e=base64;"),
                Arguments.of(defaults.withCompressionAlgorithm(CompressionAlgorithm.ZSTD), "v=1;c=zstd;e=base64;"),
                Arguments.of(defaults.withEncodingAlgorithm(EncodingAlgorithm.BASE64), "v=1;c=none;e=base64;"),
                Arguments.of(defaults.withEncodingAlgorithm(EncodingAlgorithm.ASCII85), "v=1;c=none;e=ascii85;"));
    }

    @ParameterizedTest
    @MethodSource("decodingOutboundConfigurations")
    void modifyRequest_freshPayloadOverTheLimitIsRefusedBeforeEncoding(SqsCodecInterceptor configured, String metadataPrefix) {
        SqsCodecInterceptor interceptor = configured.withMaxDecodedPayloadBytes(MULTIBYTE_BODY_BYTES - 1);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(MULTIBYTE_BODY)
                .build();

        assertThatThrownBy(() -> interceptor.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Payload has 600 bytes, over the 599-byte maxDecodedPayloadBytes of "
                        + "a send configured to compress or encode");
    }

    @ParameterizedTest
    @MethodSource("decodingOutboundConfigurations")
    void modifyRequest_freshPayloadAtTheLimitIsSentAndReadBack(SqsCodecInterceptor configured, String metadataPrefix) {
        SqsCodecInterceptor interceptor = configured.withMaxDecodedPayloadBytes(MULTIBYTE_BODY_BYTES);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(MULTIBYTE_BODY)
                .build();

        SendMessageRequest sent = (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());
        ReceiveMessageResponse received = (ReceiveMessageResponse) interceptor.modifyResponse(
                new ModifyResponseContext(ReceiveMessageResponse.builder()
                        .messages(Message.builder()
                                .body(sent.messageBody())
                                .messageAttributes(sent.messageAttributes())
                                .build())
                        .build()),
                new ExecutionAttributes());

        assertThat(sent.messageAttributes().get(CodecAttributes.META).stringValue()).startsWith(metadataPrefix);
        assertThat(received.messages().get(0).body()).isEqualTo(MULTIBYTE_BODY);
    }

    @Test
    void modifyRequest_freshPayloadOverTheLimitIsRefusedEvenWhenItWouldBeSentUncompressed() {
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP);
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody("abc")
                .build();

        // Within the limit, gzip and Base64 make "abc" larger, so skipCompressionWhenLarger sends it as is...
        SendMessageRequest sent = (SendMessageRequest) interceptor.withMaxDecodedPayloadBytes(3).modifyRequest(
                new ModifyRequestContext(request),
                new ExecutionAttributes());
        assertThat(sent.messageAttributes().get(CodecAttributes.META).stringValue()).startsWith("v=1;c=none;e=none;");
        // ...but over it, the configured codec decides, before the fallback is considered.
        assertThatThrownBy(() -> interceptor.withMaxDecodedPayloadBytes(2)
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Payload has 3 UTF-16 code units, so more UTF-8 bytes than the 2-byte "
                        + "maxDecodedPayloadBytes of a send configured to compress or encode");
    }

    @ParameterizedTest
    @MethodSource("decodingOutboundConfigurations")
    void modifyRequest_freshPayloadWithMoreCodeUnitsThanTheLimitIsRefusedBeforeConverting(
            SqsCodecInterceptor configured,
            String metadataPrefix) {
        // As many code units as the multibyte body has bytes: refused on its code units, before the UTF-8 conversion.
        SqsCodecInterceptor interceptor = configured.withMaxDecodedPayloadBytes(MULTIBYTE_BODY_BYTES - 1);
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(
                        SendMessageBatchRequestEntry.builder().id("1").messageBody("fits").build(),
                        SendMessageBatchRequestEntry.builder().id("2").messageBody("a".repeat(MULTIBYTE_BODY_BYTES)).build())
                .build();

        assertThatThrownBy(() -> interceptor.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Payload has 600 UTF-16 code units, so more UTF-8 bytes than the 599-byte "
                        + "maxDecodedPayloadBytes of a send configured to compress or encode");
    }

    @Test
    void modifyRequest_checksumOnlyPayloadOverTheLimitIsSent() {
        SendMessageRequest request = SendMessageRequest.builder()
                .messageBody(MULTIBYTE_BODY)
                .build();

        SendMessageRequest sent = (SendMessageRequest) SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(1)
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(sent.messageBody()).isEqualTo(MULTIBYTE_BODY);
        assertThat(sent.messageAttributes().get(CodecAttributes.META).stringValue()).startsWith("v=1;c=none;e=none;h=md5;");
    }

    @ParameterizedTest
    @MethodSource("decodingOutboundConfigurations")
    void modifyRequest_batchWithOneFreshEntryOverTheLimitIsRefusedAsAWhole(
            SqsCodecInterceptor configured,
            String metadataPrefix) {
        SqsCodecInterceptor interceptor = configured.withMaxDecodedPayloadBytes(MULTIBYTE_BODY_BYTES - 1);
        SendMessageBatchRequest request = SendMessageBatchRequest.builder()
                .entries(
                        SendMessageBatchRequestEntry.builder().id("1").messageBody("fits").build(),
                        SendMessageBatchRequestEntry.builder().id("2").messageBody(MULTIBYTE_BODY).build())
                .build();

        assertThatThrownBy(() -> interceptor.modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Payload has 600 bytes, over the 599-byte maxDecodedPayloadBytes of "
                        + "a send configured to compress or encode");
    }

    @ParameterizedTest
    @EnumSource(value = CompressionAlgorithm.class, names = {"GZIP", "ZSTD"})
    void modifyResponse_bombStopsAtTheConfiguredLimitWhateverItsRawLength(CompressionAlgorithm compressionAlgorithm) {
        String body = Base64PayloadCodec.instance().encodeToString(
                compressionAlgorithm.implementation().compress(new byte[8 * 1024 * 1024]));
        // The raw length is the sender's claim, so it doesn't bound the decompression: the configured limit does. (The
        // zstd frame holds 8 MiB of content with a 2 MiB window, over the 1 MiB window a 1 MiB limit admits, so it's
        // decoded in one step, bounded the same way, and refused when its largest permitted output is too small.)
        ReceiveMessageResponse response = receivedWith(body, "v=1;c=" + compressionAlgorithm.id() + ";e=base64;h=none;l=" + 8 * 1024 * 1024);
        String expectedMessage = compressionAlgorithm == CompressionAlgorithm.ZSTD
                ? "zstd's one-step decoder reported its largest permitted output buffer (1048576 bytes) too small"
                : "Decompressed payload with gzip exceeds 1048576 bytes";

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(1024 * 1024)
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage(expectedMessage);
    }

    @Test
    void modifyResponse_oneMessageOverTheLimitFailsTheWholeReceive() {
        ReceiveMessageResponse overTheLimit = receivedWith(
                Base64PayloadCodec.instance().encodeToString("hello".getBytes(StandardCharsets.UTF_8)),
                "v=1;c=none;e=base64;h=none");
        ReceiveMessageResponse response = ReceiveMessageResponse.builder()
                .messages(Message.builder().body("plain").build(), overTheLimit.messages().get(0))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(4)
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class);
    }

    @Test
    void modifyResponse_payloadLongerThanItsRawLengthIsAMismatch() {
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(
                compressedBody(CompressionAlgorithm.GZIP, PAYLOAD),
                "v=1;c=gzip;e=base64;h=none;l=" + (length - 1));

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(CompressionException.class)
                .isNotInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Decompressed payload with gzip has " + length + " bytes, but its metadata declares " + (length - 1));
    }

    @Test
    void modifyResponse_rawLengthLargerThanThePayloadIsAMismatch() {
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(
                compressedBody(CompressionAlgorithm.SNAPPY, PAYLOAD),
                "v=1;c=snappy;e=base64;h=none;l=" + (length + 1));

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(CompressionException.class)
                .isNotInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Decompressed payload with snappy has " + length + " bytes, but its metadata declares " + (length + 1));
    }

    @Test
    void modifyResponse_multibyteUtf8MatchesItsRawLength() {
        String payload = "{\"name\":\"Jyväskylä 🦊\"}";
        int length = payload.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(
                compressedBody(CompressionAlgorithm.ZSTD, payload),
                "v=1;c=zstd;e=base64;h=none;l=" + length);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(length)
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(payload);
    }

    @Test
    void modifyRequest_preEncodedPayloadsAreBoundedToo() {
        String bomb = Base64PayloadCodec.instance().encodeToString(
                CompressionAlgorithm.ZSTD.implementation().compress(new byte[8 * 1024 * 1024]));
        Map<String, MessageAttributeValue> attributes = Map.of(
                CodecAttributes.META,
                MessageAttributeUtils.stringAttribute("v=1;c=zstd;e=base64;h=none;l=" + 1024 * 1024));
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor().withMaxDecodedPayloadBytes(1024 * 1024);
        SendMessageRequest single = SendMessageRequest.builder().messageBody(bomb).messageAttributes(attributes).build();
        SendMessageBatchRequest batch = SendMessageBatchRequest.builder()
                .entries(SendMessageBatchRequestEntry.builder().id("1").messageBody(bomb).messageAttributes(attributes).build())
                .build();

        assertThatThrownBy(() -> interceptor.modifyRequest(new ModifyRequestContext(single), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class);
        assertThatThrownBy(() -> interceptor.modifyRequest(new ModifyRequestContext(batch), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1})
    void modifyRequest_preEncodedPayloadWithAWrongRawLengthIsAMismatch(int offset) {
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        Map<String, MessageAttributeValue> attributes = Map.of(
                CodecAttributes.META,
                MessageAttributeUtils.stringAttribute("v=1;c=gzip;e=base64;h=none;l=" + (length + offset)));
        String body = compressedBody(CompressionAlgorithm.GZIP, PAYLOAD);
        SendMessageRequest single = SendMessageRequest.builder().messageBody(body).messageAttributes(attributes).build();
        SendMessageBatchRequest batch = SendMessageBatchRequest.builder()
                .entries(SendMessageBatchRequestEntry.builder().id("1").messageBody(body).messageAttributes(attributes).build())
                .build();
        String mismatch = "Decompressed payload with gzip has " + length + " bytes, but its metadata declares " + (length + offset);

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(single), new ExecutionAttributes()))
                .isInstanceOf(CompressionException.class)
                .isNotInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage(mismatch);
        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(batch), new ExecutionAttributes()))
                .isInstanceOf(CompressionException.class)
                .isNotInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage(mismatch);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ";l=", ";l=abc", ";l=-5", ";l=99999999999"})
    void modifyResponse_decodesACompressedPayloadWithoutAUsableRawLength(String rawLength) {
        ReceiveMessageResponse response = receivedWith(
                streamedZstdBody(PAYLOAD, 3),
                "v=1;c=zstd;e=base64;h=none" + rawLength);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_readsAStreamedFrameWhoseWindowExceedsItsRawLength() {
        // 0.5.x streamed zstd frames declare the level's window (2 MiB here), far over a 12-byte raw length.
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(streamedZstdBody(PAYLOAD, 3), "v=1;c=zstd;e=base64;h=none;l=" + length);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_readsA05xMaximumLevelFrameAtTheDefaultLimit() {
        // The maximum level streams with a 128 MiB window, over what the default 16 MiB limit needs, even for a few
        // bytes: such a frame is decoded in one step, which allocates no separate window buffer.
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(streamedZstdBody(PAYLOAD, 22), "v=1;c=zstd;e=base64;h=none;l=" + length);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @Test
    void modifyResponse_streamedFrameIsCheckedAgainstARawLengthItDeclares() {
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(streamedZstdBody(PAYLOAD, 3), "v=1;c=zstd;e=base64;h=none;l=" + (length + 1));

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(CompressionException.class)
                .hasMessage("Decompressed payload with zstd has " + length + " bytes, but its metadata declares " + (length + 1));
    }

    @Test
    void modifyResponse_zstdBombWithinItsWindowStopsWhenItsOutputPassesTheLimit() {
        // A streamed level-3 frame declares a 2 MiB window, within a 4 MiB limit, so only the output bound stops it.
        ReceiveMessageResponse response = receivedWith(
                streamedZstdBody("\0".repeat(8 * 1024 * 1024), 3),
                "v=1;c=zstd;e=base64;h=none");

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .withMaxDecodedPayloadBytes(4 * 1024 * 1024)
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(DecompressedPayloadTooLargeException.class)
                .hasMessage("Decompressed payload with zstd exceeds 4194304 bytes");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "01", "+1", "2", "02", "3", "2.0", "1.", "1.01", "1.x", "1.1.1"})
    void modifyResponse_refusesAVersionOtherThanOneOrOneOfItsMinors(String version) {
        ReceiveMessageResponse response = receivedWith(compressedBody(CompressionAlgorithm.ZSTD, PAYLOAD), "v=" + version + ";c=zstd;e=base64;h=none;l=12");

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(UnsupportedCodecMetadataException.class)
                .hasMessage("Unsupported codec version: " + version);
    }

    @Test
    void modifyRequest_preEncodedPayloadWithoutARawLengthIsValidatedAndSentUnchanged() {
        String body = streamedZstdBody(PAYLOAD, 3);
        Map<String, MessageAttributeValue> attributes = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c=zstd;e=base64;h=none"));
        SendMessageRequest request = SendMessageRequest.builder().messageBody(body).messageAttributes(attributes).build();

        SendMessageRequest sent = (SendMessageRequest) SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(request), new ExecutionAttributes());

        assertThat(sent).isSameAs(request);
    }

    @Test
    void modifyResponse_decodesACompressedMessageWithALaterMinorVersion() {
        int length = PAYLOAD.getBytes(StandardCharsets.UTF_8).length;
        ReceiveMessageResponse response = receivedWith(
                compressedBody(CompressionAlgorithm.ZSTD, PAYLOAD),
                "v=1.3;c=zstd;e=base64;h=none;l=" + length);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(PAYLOAD);
    }

    @Test
    void modifyRequest_preEncodedLaterMinorVersionIsSentWithItsMetadataUnchanged() {
        Map<String, MessageAttributeValue> attributes = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute(
                        "v=1.3;c=zstd;e=base64;h=none;l=" + PAYLOAD.getBytes(StandardCharsets.UTF_8).length));
        String body = compressedBody(CompressionAlgorithm.ZSTD, PAYLOAD);
        SendMessageRequest single = SendMessageRequest.builder().messageBody(body).messageAttributes(attributes).build();
        SendMessageBatchRequest batch = SendMessageBatchRequest.builder()
                .entries(SendMessageBatchRequestEntry.builder().id("1").messageBody(body).messageAttributes(attributes).build())
                .build();
        SqsCodecInterceptor interceptor = SqsCodecInterceptor.defaultInterceptor();

        assertThat(interceptor.modifyRequest(new ModifyRequestContext(single), new ExecutionAttributes())).isSameAs(single);
        assertThat(interceptor.modifyRequest(new ModifyRequestContext(batch), new ExecutionAttributes())).isEqualTo(batch);
    }

    @Test
    void modifyResponse_decodesAnotherSpellingOfAnAscii85FinalGroupToTheSameBytes() {
        // "Man " and a zero byte: the encoder writes the final group "!!", and "!\"" decodes to the same byte.
        String metadata = "v=1;c=none;e=ascii85;h=none";

        for (String body : List.of("9jqo^!!", "9jqo^!\"")) {
            ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                    .modifyResponse(new ModifyResponseContext(receivedWith(body, metadata)), new ExecutionAttributes());
            assertThat(decoded.messages().get(0).body()).as(body).isEqualTo("Man \0");
        }
    }

    @ParameterizedTest
    @MethodSource("nonUtf8PayloadCases")
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void modifyResponse_refusesADecodedPayloadThatIsNotUtf8(String body, String metadata) {
        ReceiveMessageResponse response = receivedWith(body, metadata);

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Decoded payload is not valid UTF-8");
    }

    @ParameterizedTest
    @MethodSource("nonUtf8PayloadCases")
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void modifyRequest_refusesAPreEncodedPayloadThatIsNotUtf8(String body, String metadata) {
        Map<String, MessageAttributeValue> attributes = Map.of(CodecAttributes.META, MessageAttributeUtils.stringAttribute(metadata));
        SendMessageRequest single = SendMessageRequest.builder().messageBody(body).messageAttributes(attributes).build();
        SendMessageBatchRequest batch = SendMessageBatchRequest.builder()
                .entries(SendMessageBatchRequestEntry.builder().id("1").messageBody(body).messageAttributes(attributes).build())
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(single), new ExecutionAttributes()))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Decoded payload is not valid UTF-8");
        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(batch), new ExecutionAttributes()))
                .isInstanceOf(InvalidPayloadException.class)
                .hasMessage("Decoded payload is not valid UTF-8");
    }

    @Test
    void modifyResponse_checksumMismatchOutranksInvalidUtf8() {
        String otherChecksum = ChecksumAlgorithm.MD5.implementation().checksum(new byte[] {0});
        ReceiveMessageResponse response = receivedWith(
                Base64PayloadCodec.instance().encodeToString(new byte[] {(byte) 0xff}),
                "v=1;c=none;e=base64;h=md5;s=" + otherChecksum);

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes()))
                .isInstanceOf(ChecksumValidationException.class)
                .hasMessage("Payload checksum mismatch");
    }

    @Test
    void modifyRequest_preEncodedChecksumMismatchOutranksInvalidUtf8() {
        String otherChecksum = ChecksumAlgorithm.MD5.implementation().checksum(new byte[] {0});
        SendMessageRequest preEncoded = SendMessageRequest.builder()
                .messageBody(Base64PayloadCodec.instance().encodeToString(new byte[] {(byte) 0xff}))
                .messageAttributes(Map.of(
                        CodecAttributes.META,
                        MessageAttributeUtils.stringAttribute("v=1;c=none;e=base64;h=md5;s=" + otherChecksum)))
                .build();

        assertThatThrownBy(() -> SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(preEncoded), new ExecutionAttributes()))
                .isInstanceOf(ChecksumValidationException.class)
                .hasMessage("Payload checksum mismatch");
    }

    @Test
    void modifyResponse_streamedFrameDecodesMultibyteText() {
        String payload = "{\"name\":\"Jyväskylä 🦊\"}";
        String checksum = ChecksumAlgorithm.MD5.implementation().checksum(payload.getBytes(StandardCharsets.UTF_8));
        ReceiveMessageResponse response = receivedWith(streamedZstdBody(payload, 3), "v=1;c=zstd;e=base64;h=md5;s=" + checksum);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(response), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(payload);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("messagesWrittenByTheReleased063")
    void modifyResponse_readsMessagesWrittenByTheReleased063(String scenario, String metadata, String body, String expected) {
        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(receivedWith(body, metadata)), new ExecutionAttributes());

        assertThat(decoded.messages().get(0).body()).isEqualTo(expected);
    }

    /**
     * Messages like the ones waiting in queues, recorded from the 0.6.3 published in GitHub Packages. Never regenerate
     * them with the current code: a change to both writing and reading would then pass unnoticed.
     */
    private static Stream<Arguments> messagesWrittenByTheReleased063() {
        String text = "{\"city\":\"Jyväskylä 🦊\",\"tags\":[\"a\",\"b\"]}\n".repeat(10);
        return Stream.of(
                Arguments.of("checksum only", "v=1;c=none;e=none;h=md5;s=RmDXld_zM3beDrUeiuCdcw", text, text),
                Arguments.of("base64", "v=1;c=none;e=base64;h=md5;s=6rqg3-3VzYZdAxb2FyYgGQ", "4KC-4KC_IQ", "\u083e\u083f!"),
                Arguments.of(
                        "gzip with SHA-256",
                        "v=1;c=gzip;e=base64;h=sha256;s=A23JMR0s_wf_g2tXtr3p1Dd-yuH8RzMD8a9W8KDbiSw;l=450",
                        "H4sIAAAAAAAA_6tWSs4sqVSyUvKqLDu8pDi7MufwEoUP85d1KekolSSmFytZRSslAtlJSrG1XNWjigefYgDXgrr1wgEAAA",
                        text),
                Arguments.of(
                        "snappy",
                        "v=1;c=snappy;e=base64;h=md5;s=RmDXld_zM3beDrUeiuCdcw;l=450",
                        "wgOweyJjaXR5IjoiSnl2w6Rza3lsw6Qg8J-miiIsInRhZ3MiOlsiYSIsImIiXX0K_i0A_i0A_i0A_i0A_i0A_i0AUi0A",
                        text),
                Arguments.of(
                        "zstd",
                        "v=1;c=zstd;e=base64;h=md5;s=RmDXld_zM3beDrUeiuCdcw;l=450",
                        "KLUv_WDCALUBANQCeyJjaXR5IjoiSnl2w6Rza3lsw6Qg8J-miiIsInRhZ3MiOlsiYSIsImIiXX0KAQCVhKoqAw",
                        text),
                Arguments.of(
                        "zstd MAXIMUM",
                        "v=1;c=zstd;e=base64;h=md5;s=RmDXld_zM3beDrUeiuCdcw;l=450",
                        "KLUv_WDCAL0BAOQCeyJjaXR5IjoiSnl2w6Rza3lsw6Qg8J-miiIsInRhZ3MiOlsiYSIsImIiXX0KewEAjoSqKgM",
                        text));
    }

    @Test
    void modifyRequest_writesUrlSafeUnpaddedBase64() {
        SendMessageRequest sent = sent(
                SqsCodecInterceptor.defaultInterceptor().withEncodingAlgorithm(EncodingAlgorithm.BASE64),
                "\u083e\u083f!");

        assertThat(sent.messageBody()).isEqualTo("4KC-4KC_IQ");
    }

    @ParameterizedTest
    @MethodSource("writeCases")
    void modifyRequest_writesTheRawLengthExactlyWhenCompressed(SqsCodecInterceptor configured, String expectedKeys) {
        SendMessageRequest sent = sent(configured, COMPRESSIBLE_PAYLOAD);

        String metadata = metadataOf(sent);
        assertThat(metadata).startsWith("v=1;" + expectedKeys);
        if (expectedKeys.startsWith("c=none")) {
            assertThat(metadata).doesNotContain("l=");
        } else {
            assertThat(metadata).endsWith(";l=" + COMPRESSIBLE_PAYLOAD.getBytes(StandardCharsets.UTF_8).length);
        }
        ReceiveMessageResponse decoded = (ReceiveMessageResponse) configured.modifyResponse(
                new ModifyResponseContext(receivedWith(sent.messageBody(), metadata)),
                new ExecutionAttributes());
        assertThat(decoded.messages().get(0).body()).isEqualTo(COMPRESSIBLE_PAYLOAD);
    }

    @Test
    @SuppressWarnings("deprecation") // exercises the setting kept for 0.5.x callers
    void withIncludeRawPayloadLength_isIgnoredSoTheRawLengthIsAlwaysWritten() {
        SqsCodecInterceptor gzip = SqsCodecInterceptor.defaultInterceptor().withCompressionAlgorithm(CompressionAlgorithm.GZIP);

        for (boolean includeRawPayloadLength : new boolean[] {false, true}) {
            SqsCodecInterceptor configured = gzip.withIncludeRawPayloadLength(includeRawPayloadLength);
            assertThat(configured).isSameAs(gzip);
            assertThat(metadataOf(sent(configured, COMPRESSIBLE_PAYLOAD)))
                    .startsWith("v=1;c=gzip;e=base64;h=md5;")
                    .endsWith(";l=" + COMPRESSIBLE_PAYLOAD.getBytes(StandardCharsets.UTF_8).length);
        }
    }

    private static Stream<Arguments> writeCases() {
        SqsCodecInterceptor defaults = SqsCodecInterceptor.defaultInterceptor();
        return Stream.of(
                Arguments.of(defaults, "c=none;e=none;h=md5;"),
                Arguments.of(defaults.withCompressionAlgorithm(CompressionAlgorithm.GZIP), "c=gzip;e=base64;h=md5;"),
                Arguments.of(defaults.withCompressionAlgorithm(CompressionAlgorithm.ZSTD), "c=zstd;e=base64;h=md5;"),
                Arguments.of(
                        defaults.withCompressionAlgorithm(CompressionAlgorithm.ZSTD).withCompressionLevel(CompressionLevel.MAXIMUM),
                        "c=zstd;e=base64;h=md5;"),
                Arguments.of(defaults.withCompressionAlgorithm(CompressionAlgorithm.SNAPPY), "c=snappy;e=base64;h=md5;"),
                Arguments.of(
                        defaults.withEncodingAlgorithm(EncodingAlgorithm.BASE64).withChecksumAlgorithm(ChecksumAlgorithm.SHA256),
                        "c=none;e=base64;h=sha256;"),
                Arguments.of(
                        defaults.withEncodingAlgorithm(EncodingAlgorithm.ASCII85).withChecksumAlgorithm(ChecksumAlgorithm.NONE),
                        "c=none;e=ascii85;h=none"));
    }

    private static SendMessageRequest sent(SqsCodecInterceptor interceptor, String payload) {
        return (SendMessageRequest) interceptor.modifyRequest(
                new ModifyRequestContext(SendMessageRequest.builder().messageBody(payload).build()),
                new ExecutionAttributes());
    }

    private static String metadataOf(SendMessageRequest request) {
        return request.messageAttributes().get(CodecAttributes.META).stringValue();
    }

    /**
     * One byte, 0xff, that is never valid UTF-8, behind each decoding path, with a valid checksum or none; and, after
     * more valid text than the check's buffer holds, an invalid byte and a truncated character.
     */
    private static Stream<Arguments> nonUtf8PayloadCases() {
        byte[] notUtf8 = {(byte) 0xff};
        String md5 = ChecksumAlgorithm.MD5.implementation().checksum(notUtf8);
        String base64 = Base64PayloadCodec.instance().encodeToString(notUtf8);
        String gzipBase64 = Base64PayloadCodec.instance().encodeToString(CompressionAlgorithm.GZIP.implementation().compress(notUtf8));
        return Stream.of(
                Arguments.of(base64, "v=1;c=none;e=base64;h=md5;s=" + md5),
                Arguments.of(base64, "v=1;c=none;e=base64;h=none"),
                Arguments.of(Ascii85PayloadCodec.instance().encodeToString(notUtf8), "v=1;c=none;e=ascii85;h=md5;s=" + md5),
                Arguments.of(gzipBase64, "v=1;c=gzip;e=base64;h=md5;s=" + md5 + ";l=1"),
                Arguments.of(gzipBase64, "v=1;c=gzip;e=base64;h=md5;s=" + md5),
                Arguments.of(gzipAfterLongText(notUtf8), "v=1;c=gzip;e=base64;h=none"),
                Arguments.of(gzipAfterLongText(new byte[] {(byte) 0xe2, (byte) 0x82}), "v=1;c=gzip;e=base64;h=none"));
    }

    private static String gzipAfterLongText(byte[] tail) {
        byte[] text = "a".repeat(10_000).getBytes(StandardCharsets.UTF_8);
        byte[] payload = Arrays.copyOf(text, text.length + tail.length);
        System.arraycopy(tail, 0, payload, text.length, tail.length);
        return Base64PayloadCodec.instance().encodeToString(CompressionAlgorithm.GZIP.implementation().compress(payload));
    }

    @Test
    @Timeout(value = 30, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void modifyResponseAndRequest_acceptMultibyteTextLongerThanTheUtf8CheckBuffer() {
        // Two-, three- and four-byte characters, the last a surrogate pair, repeated past the check's 4096-char buffer;
        // the leading "a" shifts them so a surrogate pair straddles each 4096-char boundary.
        String payload = "a" + "é€🦊".repeat(3_000);
        String metadata = "v=1;c=gzip;e=base64;h=none;l=" + payload.getBytes(StandardCharsets.UTF_8).length;
        String body = compressedBody(CompressionAlgorithm.GZIP, payload);

        ReceiveMessageResponse decoded = (ReceiveMessageResponse) SqsCodecInterceptor.defaultInterceptor()
                .modifyResponse(new ModifyResponseContext(receivedWith(body, metadata)), new ExecutionAttributes());
        SendMessageRequest preEncoded = SendMessageRequest.builder()
                .messageBody(body)
                .messageAttributes(Map.of(CodecAttributes.META, MessageAttributeUtils.stringAttribute(metadata)))
                .build();

        assertThat(decoded.messages().get(0).body()).isEqualTo(payload);
        assertThat(SqsCodecInterceptor.defaultInterceptor()
                .modifyRequest(new ModifyRequestContext(preEncoded), new ExecutionAttributes()))
                .isSameAs(preEncoded);
    }

    /** A zstd frame as 0.5.x wrote it: streamed, so it declares its level's window and no content size. */
    private static String streamedZstdBody(String payload, int level) {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            try (ZstdOutputStreamNoFinalizer zstd = new ZstdOutputStreamNoFinalizer(output, level)) {
                zstd.write(payload.getBytes(StandardCharsets.UTF_8));
            }
            return Base64PayloadCodec.instance().encodeToString(output.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String compressedBody(CompressionAlgorithm compressionAlgorithm, String payload) {
        return Base64PayloadCodec.instance().encodeToString(
                compressionAlgorithm.implementation().compress(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private static ReceiveMessageResponse receivedWith(String body, String metadata) {
        return ReceiveMessageResponse.builder()
                .messages(Message.builder()
                        .body(body)
                        .messageAttributes(Map.of(CodecAttributes.META, MessageAttributeUtils.stringAttribute(metadata)))
                        .build())
                .build();
    }

    private static Stream<Arguments> defaultedAttributeCases() {
        Map<String, MessageAttributeValue> emptyAttributes = Map.of();
        Map<String, MessageAttributeValue> missingChecksum = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c=gzip;e=base64;l=12"));
        Map<String, MessageAttributeValue> missingCompression = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;e=none;h=md5;s="
                        + ChecksumAlgorithm.MD5.implementation().checksum(PAYLOAD.getBytes(StandardCharsets.UTF_8))));

        return Stream.of(
                Arguments.of(emptyAttributes, CompressionAlgorithm.NONE),
                Arguments.of(missingCompression, CompressionAlgorithm.NONE),
                Arguments.of(missingChecksum, CompressionAlgorithm.GZIP));
    }

    private static Stream<Arguments> receiveMessageAttributeCases() {
        List<String> codecAttributes = List.of(CodecAttributes.META);
        List<String> shopIdAndCodecAttributes = Stream.concat(
                Stream.of("shopId"),
                codecAttributes.stream())
                .toList();
        return Stream.of(
                Arguments.of(
                        "adds codec attributes when missing",
                        List.of(),
                        false,
                        codecAttributes),
                Arguments.of(
                        "adds codec attributes while preserving existing",
                        List.of("shopId"),
                        false,
                        shopIdAndCodecAttributes),
                Arguments.of(
                        "skips when codec attributes already present",
                        codecAttributes,
                        true,
                        codecAttributes),
                Arguments.of(
                        "skips when all attributes requested",
                        List.of("All"),
                        true,
                        List.of("All")));
    }

    // Each corrupt payload with a usable l, as 0.6.0 writers send, and without one, as 0.5.x writers could: corrupt
    // compression is reported either way.
    private static Stream<Arguments> invalidCompressedPayloadCases() {
        return Stream.of(";l=1024", "").flatMap(rawLength -> Stream.of(
                Arguments.of(
                        CompressionAlgorithm.GZIP,
                        encodedGarbagePayload("not-gzip"),
                        rawLength,
                        "Failed to decompress payload with gzip"),
                Arguments.of(
                        CompressionAlgorithm.SNAPPY,
                        encodedGarbagePayload("not-snappy"),
                        rawLength,
                        "Failed to decompress payload with snappy"),
                Arguments.of(
                        CompressionAlgorithm.ZSTD,
                        encodedGarbagePayload("not-zstd"),
                        rawLength,
                        "Failed to decompress payload with zstd")));
    }

    private static String encodedGarbagePayload(String payload) {
        return Base64PayloadCodec.instance().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    private static Stream<Arguments> codecConfigurationPairs() {
        return Arrays.stream(CompressionAlgorithm.values())
                .flatMap(messageCompression -> Arrays.stream(CompressionAlgorithm.values())
                        .map(interceptorCompression -> Arguments.of(
                                messageCompression,
                                interceptorCompression)));
    }

    private static Stream<Arguments> checksumConfigurationPairs() {
        return Arrays.stream(ChecksumAlgorithm.values())
                .flatMap(messageChecksum -> Arrays.stream(ChecksumAlgorithm.values())
                        .map(interceptorChecksum -> Arguments.of(messageChecksum, interceptorChecksum)));
    }

    private static Stream<ChecksumAlgorithm> checksumAlgorithms() {
        return Stream.of(ChecksumAlgorithm.MD5, ChecksumAlgorithm.SHA256);
    }

    private static ChecksumAlgorithm otherChecksumAlgorithm(ChecksumAlgorithm checksumAlgorithm) {
        return checksumAlgorithm == ChecksumAlgorithm.MD5 ? ChecksumAlgorithm.SHA256 : ChecksumAlgorithm.MD5;
    }

    private static Stream<Arguments> unsupportedAttributeCases() {
        Map<String, MessageAttributeValue> unsupportedCompression = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c=lz4;e=base64;h=md5"));
        Map<String, MessageAttributeValue> unsupportedChecksum = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=crc32"));
        Map<String, MessageAttributeValue> unsupportedEncoding = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c=none;e=base85;h=md5"));
        Map<String, MessageAttributeValue> unsupportedVersion = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=3;c=none;e=none;h=md5"));
        Map<String, MessageAttributeValue> missingVersion = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("c=zstd;e=base64;h=none;l=12"));
        Map<String, MessageAttributeValue> noOpMetadata = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=none"));
        Map<String, MessageAttributeValue> invalidFormat = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c"));
        Map<String, MessageAttributeValue> duplicateKey = Map.of(
                CodecAttributes.META, MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;c=zstd"));

        return Stream.of(
                Arguments.of(
                        unsupportedCompression,
                        UnsupportedAlgorithmException.class,
                        "Unsupported payload compression: lz4"),
                Arguments.of(
                        unsupportedChecksum,
                        UnsupportedAlgorithmException.class,
                        "Unsupported checksum algorithm: crc32"),
                Arguments.of(
                        unsupportedEncoding,
                        UnsupportedAlgorithmException.class,
                        "Unsupported payload encoding: base85"),
                Arguments.of(
                        unsupportedVersion,
                        UnsupportedCodecMetadataException.class,
                        "Unsupported codec version: 3"),
                Arguments.of(
                        missingVersion,
                        UnsupportedCodecMetadataException.class,
                        "Missing required codec metadata key: v"),
                Arguments.of(
                        noOpMetadata,
                        UnsupportedCodecMetadataException.class,
                        "Codec metadata must enable compression, encoding or checksum"),
                Arguments.of(
                        invalidFormat,
                        UnsupportedCodecMetadataException.class,
                        "Unsupported codec metadata: v=1;c"),
                Arguments.of(
                        duplicateKey,
                        UnsupportedCodecMetadataException.class,
                        "Duplicate codec metadata key: c"));
    }

    private static Stream<CompressionAlgorithm> configurableCompressionAlgorithms() {
        return Stream.of(
                CompressionAlgorithm.GZIP,
                CompressionAlgorithm.ZSTD);
    }

    private static String payloadWithEqualEncodedLengthForGzip() {
        Codec codec = new Codec(CompressionAlgorithm.GZIP);
        for (int length = 1; length <= 4096; length++) {
            String payload = "a".repeat(length);
            byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);
            if (codec.encode(payloadBytes).length == payloadBytes.length) {
                return payload;
            }
        }
        throw new AssertionError("Expected to find a GZIP payload with equal encoded length within 4096 bytes");
    }

    private static Map<String, MessageAttributeValue> codecAttributes(
            byte[] payloadBytes,
            CompressionAlgorithm compressionAlgorithm,
            ChecksumAlgorithm checksumAlgorithm) {
        if (compressionAlgorithm == CompressionAlgorithm.NONE
                && checksumAlgorithm == ChecksumAlgorithm.NONE) {
            return Map.of();
        }
        CodecConfiguration configuration = new CodecConfiguration(
                CodecAttributes.VERSION_VALUE,
                compressionAlgorithm,
                compressionAlgorithm == CompressionAlgorithm.NONE
                        ? EncodingAlgorithm.NONE
                        : EncodingAlgorithm.BASE64,
                checksumAlgorithm);
        Map<String, MessageAttributeValue> attributes = new HashMap<>();
        CodecMetadataAttributeHandler.forOutbound(configuration, payloadBytes)
                .applyTo(attributes);
        return attributes;
    }

    private static String encodedPlainPayload(String payload, EncodingAlgorithm encodingAlgorithm) {
        return new String(
                encodingAlgorithm.implementation().encode(payload.getBytes(StandardCharsets.UTF_8)),
                StandardCharsets.UTF_8);
    }

    private static Map<String, MessageAttributeValue> preEncodedAttributesWithCustomAttributes(int customAttributeCount) {
        Map<String, MessageAttributeValue> attributes = customAttributes(customAttributeCount);
        attributes.putAll(codecAttributes(
                PAYLOAD.getBytes(StandardCharsets.UTF_8),
                CompressionAlgorithm.NONE,
                ChecksumAlgorithm.MD5));
        return attributes;
    }

    private static SendMessageBatchRequestEntry batchEntryWithCustomAttributes(String id, int customAttributeCount) {
        return SendMessageBatchRequestEntry.builder()
                .id(id)
                .messageBody(PAYLOAD)
                .messageAttributes(customAttributes(customAttributeCount))
                .build();
    }

    private static Map<String, MessageAttributeValue> customAttributes(int count) {
        Map<String, MessageAttributeValue> attributes = new HashMap<>();
        for (int index = 0; index < count; index++) {
            attributes.put("custom-" + index, MessageAttributeUtils.stringAttribute("value-" + index));
        }
        return attributes;
    }

    private record ModifyRequestContext(SdkRequest request) implements Context.ModifyRequest {
    }

    private record ModifyResponseContext(SdkResponse response) implements Context.ModifyResponse {

        @Override
        public SdkRequest request() {
            return null;
        }

        @Override
        public SdkHttpRequest httpRequest() {
            return null;
        }

        @Override
        public Optional<RequestBody> requestBody() {
            return Optional.empty();
        }

        @Override
        public Optional<AsyncRequestBody> asyncRequestBody() {
            return Optional.empty();
        }

        @Override
        public SdkHttpResponse httpResponse() {
            return null;
        }

        @Override
        public Optional<Publisher<ByteBuffer>> responsePublisher() {
            return Optional.empty();
        }

        @Override
        public Optional<InputStream> responseBody() {
            return Optional.empty();
        }
    }
}
