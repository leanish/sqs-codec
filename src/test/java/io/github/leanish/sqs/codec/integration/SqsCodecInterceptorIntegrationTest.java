/*
 * Copyright (c) 2026 Leandro Aguiar
 * Licensed under the MIT License.
 * See LICENSE file in the project root for full license information.
 */
package io.github.leanish.sqs.codec.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.localstack.LocalStackContainer;
import org.testcontainers.utility.DockerImageName;

import io.github.leanish.sqs.codec.SqsCodecInterceptor;
import io.github.leanish.sqs.codec.algorithms.ChecksumAlgorithm;
import io.github.leanish.sqs.codec.algorithms.CompressionAlgorithm;
import io.github.leanish.sqs.codec.algorithms.EncodingAlgorithm;
import io.github.leanish.sqs.codec.algorithms.encoding.InvalidPayloadException;
import io.github.leanish.sqs.codec.attributes.ChecksumValidationException;
import io.github.leanish.sqs.codec.attributes.CodecAttributes;
import io.github.leanish.sqs.codec.attributes.MessageAttributeUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageBatchRequestEntry;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

@Tag("integration")
@Testcontainers
class SqsCodecInterceptorIntegrationTest {

    // Pinned on purpose: these tests run localstack/localstack:4.14.0 without an auth token (see LocalStack's
    // https://blog.localstack.cloud/2026-upcoming-pricing-changes/ for its policy on later images).
    // Move on once CI has an auth token, or when this test moves off LocalStack.
    @Container
    private static final LocalStackContainer LOCALSTACK = new LocalStackContainer(
            DockerImageName.parse("localstack/localstack:4.14.0"))
            .withServices("sqs");

    @Test
    void happyCase() {
        String payload = "{\"value\":42}";
        byte[] payloadBytes = payload.getBytes(StandardCharsets.UTF_8);

        try (SqsClient client = sqsClient(
                CompressionAlgorithm.ZSTD,
                ChecksumAlgorithm.MD5)) {
            String queueUrl = createQueue(client);

            client.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(payload)
                    .messageAttributes(Map.of("shopId", MessageAttributeUtils.stringAttribute("shop-1")))
                    .build());

            Message message = receiveSingleMessage(client, queueUrl);

            assertThat(message.body())
                    .isEqualTo(payload);
            assertThat(message.messageAttributes())
                    .containsKeys(
                            CodecAttributes.META,
                            "shopId");

            Map<String, MessageAttributeValue> attributes = message.messageAttributes();
            String expectedChecksum = ChecksumAlgorithm.MD5.implementation().checksum(payloadBytes);
            assertThat(attributes.get(CodecAttributes.META).stringValue())
                    .isEqualTo("v=1;c=zstd;e=base64;h=md5;s=" + expectedChecksum + ";l=12");
        }
    }

    @Test
    void noChecksum() {
        String payload = "payload-no-checksum";

        try (SqsClient client = sqsClient(
                CompressionAlgorithm.NONE,
                ChecksumAlgorithm.NONE)) {
            String queueUrl = createQueue(client);

            client.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(payload)
                    .build());

            Message message = receiveSingleMessage(client, queueUrl);

            assertThat(message.body())
                    .isEqualTo(payload);
            assertThat(message.messageAttributes()).isEmpty();
        }
    }

    @Test
    void happyCaseBatchMessages() {
        List<String> payloads = List.of(
                "{\"value\":1}",
                "{\"value\":2}",
                "{\"value\":3}");

        try (SqsClient client = sqsClient(
                CompressionAlgorithm.GZIP,
                ChecksumAlgorithm.SHA256)) {
            String queueUrl = createQueue(client);
            List<SendMessageBatchRequestEntry> entries = new ArrayList<>();
            for (int i = 0; i < payloads.size(); i++) {
                entries.add(SendMessageBatchRequestEntry.builder()
                        .id("msg-" + i)
                        .messageBody(payloads.get(i))
                        .messageAttributes(Map.of(
                                "shopId",
                                MessageAttributeUtils.stringAttribute("shop-" + i)))
                        .build());
            }

            client.sendMessageBatch(SendMessageBatchRequest.builder()
                    .queueUrl(queueUrl)
                    .entries(entries)
                    .build());

            List<Message> messages = receiveMessages(client, queueUrl, payloads.size());

            assertThat(messages)
                    .hasSize(payloads.size());
            assertThat(messages.stream().map(Message::body).toList())
                    .containsExactlyInAnyOrderElementsOf(payloads);
            for (Message message : messages) {
                Map<String, MessageAttributeValue> attributes = message.messageAttributes();
                byte[] payloadBytes = message.body().getBytes(StandardCharsets.UTF_8);

                assertThat(attributes)
                        .containsKeys(
                                CodecAttributes.META,
                                "shopId");
                assertThat(attributes.get(CodecAttributes.META).stringValue())
                        .isEqualTo(
                                "v=1;c=gzip;e=base64;h=sha256;s="
                                        + ChecksumAlgorithm.SHA256.implementation().checksum(payloadBytes)
                                        + ";l="
                                        + payloadBytes.length);
            }
        }
    }

    @Test
    void explicitEncodingWithoutCompression() {
        String payload = "{\"value\":42}";

        try (SqsClient client = sqsClient(
                CompressionAlgorithm.NONE,
                EncodingAlgorithm.BASE64,
                ChecksumAlgorithm.NONE)) {
            String queueUrl = createQueue(client);

            client.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(payload)
                    .build());

            Message message = receiveSingleMessage(client, queueUrl);

            assertThat(message.body()).isEqualTo(payload);
            assertThat(message.messageAttributes().get(CodecAttributes.META).stringValue())
                    .isEqualTo("v=1;c=none;e=base64;h=none");
        }
    }

    @Test
    void explicitAscii85EncodingWithCompression() {
        String payload = "{\"value\":42}";

        try (SqsClient client = sqsClient(
                CompressionAlgorithm.GZIP,
                EncodingAlgorithm.ASCII85,
                ChecksumAlgorithm.NONE)) {
            String queueUrl = createQueue(client);

            client.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(payload)
                    .build());

            Message message = receiveSingleMessage(client, queueUrl);

            assertThat(message.body()).isEqualTo(payload);
            assertThat(message.messageAttributes().get(CodecAttributes.META).stringValue())
                    .isEqualTo("v=1;c=gzip;e=ascii85;h=none;l=12");
        }
    }

    @Test
    void ascii85BodyTravelsUnchanged() {
        String payload = "Man is distinguished, not only by his reason, but by this singular passion from other animals, "
                + "which is a lust of the mind, that by a perseverance of delight in the continued and indefatigable "
                + "generation of knowledge, exceeds the short vehemence of any carnal pleasure.";
        // Includes the characters that JSON or XML escape: " \ & < > '
        String encoded = "9jqo^BlbD-BleB1DJ+*+F(f,q/0JhKF<GL>Cj@.4Gp$d7F!,L7@<6@)/0JDEF<G%<+EV:2F!,O<DJ+*.@<*K0@<6L(Df-"
                + "\\0Ec5e;DffZ(EZee.Bl.9pF\"AGXBPCsi+DGm>@3BB/F*&OCAfu2/AKYi(DIb:@FD,*)+C]U=@3BN#EcYf8ATD3s@q?d$Aft"
                + "VqCh[NqF<G:8+EV:.+Cf>-FD5W8ARlolDIal(DId<j@<?3r@:F%a+D58'ATD4$Bl@l3De:,-DJs`8ARoFb/0JMK@qB4^F!,R<"
                + "AKZ&-DfTqBG%G>uD.RTpAKYo'+CT/5+Cei#DII?(E,9)oF*2M7/c";
        String metadata = "v=1;c=none;e=ascii85;h=none";

        try (SqsClient raw = rawSqsClient();
                SqsClient client = sqsClient(
                        CompressionAlgorithm.NONE,
                        EncodingAlgorithm.ASCII85,
                        ChecksumAlgorithm.NONE)) {
            String writtenQueueUrl = createQueue(raw);
            client.sendMessage(SendMessageRequest.builder()
                    .queueUrl(writtenQueueUrl)
                    .messageBody(payload)
                    .build());

            Message written = receiveSingleMessage(raw, writtenQueueUrl);
            assertThat(written.body()).isEqualTo(encoded);
            assertThat(written.messageAttributes().get(CodecAttributes.META).stringValue()).isEqualTo(metadata);

            String readQueueUrl = createQueue(raw);
            raw.sendMessage(SendMessageRequest.builder()
                    .queueUrl(readQueueUrl)
                    .messageBody(encoded)
                    .messageAttributes(Map.of(
                            CodecAttributes.META,
                            MessageAttributeUtils.stringAttribute(metadata)))
                    .build());

            assertThat(receiveSingleMessage(client, readQueueUrl).body()).isEqualTo(payload);
        }
    }

    @Test
    void corruptedPayload() {
        try (SqsClient sender = rawSqsClient();
                SqsClient receiver = sqsClient(
                        CompressionAlgorithm.NONE,
                        ChecksumAlgorithm.NONE)) {
            String queueUrl = createQueue(sender);

            sender.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody("!!")
                    .messageAttributes(Map.of(
                            CodecAttributes.META,
                            MessageAttributeUtils.stringAttribute("v=1;c=zstd;e=base64;h=none;l=2")))
                    .build());

            assertReceiveThrows(
                    receiver,
                    queueUrl,
                    InvalidPayloadException.class,
                    "Invalid base64 payload");
        }
    }

    @Test
    void checksumMismatch() {
        String payload = "payload-checksum";

        try (SqsClient sender = rawSqsClient();
                SqsClient receiver = sqsClient(
                        CompressionAlgorithm.NONE,
                        ChecksumAlgorithm.MD5)) {
            String queueUrl = createQueue(sender);

            sender.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(payload)
                    .messageAttributes(Map.of(
                            CodecAttributes.META,
                            MessageAttributeUtils.stringAttribute("v=1;c=none;e=none;h=md5;s=bad;l=16")))
                    .build());

            assertReceiveThrows(
                    receiver,
                    queueUrl,
                    ChecksumValidationException.class,
                    "Payload checksum mismatch");
        }
    }

    @Test
    void receiveWithoutExplicitAttributeRequest() {
        String payload = "{\"value\":42}";

        try (SqsClient client = sqsClient(
                CompressionAlgorithm.ZSTD,
                ChecksumAlgorithm.MD5)) {
            String queueUrl = createQueue(client);

            client.sendMessage(SendMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .messageBody(payload)
                    .build());

            Message message = receiveSingleMessageWithoutAttributeNames(client, queueUrl);

            assertThat(message.body()).isEqualTo(payload);
            assertThat(message.messageAttributes()).containsKey(CodecAttributes.META);
        }
    }

    private static Message receiveSingleMessage(SqsClient client, String queueUrl) {
        return receiveMessages(client, queueUrl, 1).get(0);
    }

    private static Message receiveSingleMessageWithoutAttributeNames(SqsClient client, String queueUrl) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            ReceiveMessageResponse response = client.receiveMessage(ReceiveMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .maxNumberOfMessages(1)
                    .waitTimeSeconds(1)
                    .build());
            if (!response.messages().isEmpty()) {
                return response.messages().get(0);
            }
        }
        throw new AssertionError("Expected one message from queue " + queueUrl + " without explicit attribute request");
    }

    private static List<Message> receiveMessages(SqsClient client, String queueUrl, int expectedCount) {
        List<Message> messages = new ArrayList<>();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline && messages.size() < expectedCount) {
            ReceiveMessageResponse response = client.receiveMessage(ReceiveMessageRequest.builder()
                    .queueUrl(queueUrl)
                    .maxNumberOfMessages(Math.min(10, expectedCount - messages.size()))
                    .messageAttributeNames("All")
                    .waitTimeSeconds(1)
                    .build());
            if (!response.messages().isEmpty()) {
                messages.addAll(response.messages());
            }
        }
        if (messages.size() < expectedCount) {
            throw new AssertionError("Expected " + expectedCount + " messages from queue " + queueUrl
                    + ", received " + messages.size());
        }
        return messages;
    }

    private static void assertReceiveThrows(
            SqsClient client,
            String queueUrl,
            Class<? extends RuntimeException> expectedType,
            String expectedMessage) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            try {
                ReceiveMessageResponse response = client.receiveMessage(ReceiveMessageRequest.builder()
                        .queueUrl(queueUrl)
                        .maxNumberOfMessages(1)
                        .messageAttributeNames("All")
                        .waitTimeSeconds(1)
                        .build());
                if (response.messages().isEmpty()) {
                    continue;
                }
                throw new AssertionError("Expected receive to fail for queue " + queueUrl);
            } catch (RuntimeException e) {
                RuntimeException match = findCause(e, expectedType);
                if (match != null && expectedMessage.equals(match.getMessage())) {
                    assertThat(e).isExactlyInstanceOf(SdkClientException.class);
                    return;
                }
                throw e;
            }
        }
        throw new AssertionError("Expected receive to fail for queue " + queueUrl);
    }

    private static RuntimeException findCause(
            RuntimeException exception,
            Class<? extends RuntimeException> expectedType) {
        Throwable current = exception;
        while (current != null) {
            if (expectedType.isInstance(current)) {
                return expectedType.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }

    private static SqsClient sqsClient(
            CompressionAlgorithm compressionAlgorithm,
            ChecksumAlgorithm checksumAlgorithm) {
        return sqsClient(compressionAlgorithm, EncodingAlgorithm.NONE, checksumAlgorithm);
    }

    private static SqsClient sqsClient(
            CompressionAlgorithm compressionAlgorithm,
            EncodingAlgorithm encodingAlgorithm,
            ChecksumAlgorithm checksumAlgorithm) {
        return SqsClient.builder()
                .endpointOverride(LOCALSTACK.getEndpoint())
                .region(Region.of(LOCALSTACK.getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(LOCALSTACK.getAccessKey(), LOCALSTACK.getSecretKey())))
                .overrideConfiguration(config -> config.addExecutionInterceptor(
                        SqsCodecInterceptor.defaultInterceptor()
                                .withCompressionAlgorithm(compressionAlgorithm)
                                .withEncodingAlgorithm(encodingAlgorithm)
                                .withChecksumAlgorithm(checksumAlgorithm)
                                // Keep integration expectations deterministic for tiny test payloads.
                                .withSkipCompressionWhenLarger(false)))
                .checksumValidationEnabled(false)
                .build();
    }

    private static SqsClient rawSqsClient() {
        return SqsClient.builder()
                .endpointOverride(LOCALSTACK.getEndpoint())
                .region(Region.of(LOCALSTACK.getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(LOCALSTACK.getAccessKey(), LOCALSTACK.getSecretKey())))
                .checksumValidationEnabled(false)
                .build();
    }

    private static String createQueue(SqsClient client) {
        String queueName = "codec-it-" + UUID.randomUUID();
        return client.createQueue(CreateQueueRequest.builder()
                .queueName(queueName)
                .build())
                .queueUrl();
    }
}
