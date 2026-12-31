# sqs-codec reference

Settings, limits, attributes and exceptions. New here? Start with the [README](../README.md).

```kotlin
implementation("io.github.leanish:sqs-codec:0.6.4")
```

## Settings

Start from `SqsCodecInterceptor.defaultInterceptor()`. An interceptor never changes: use the one that each `with...` call returns.

```java
SqsClient client = SqsClient.builder()
        .overrideConfiguration(config -> config.addExecutionInterceptor(SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.GZIP)
                .withCompressionLevel(CompressionLevel.HIGH)
                .withChecksumAlgorithm(ChecksumAlgorithm.SHA256)))
        .checksumValidationEnabled(false)
        .build();
```

| Setting | Default | Options |
| --- | --- | --- |
| `withCompressionAlgorithm` | `NONE` | `ZSTD`, `GZIP`, `SNAPPY` |
| `withCompressionLevel` | the algorithm's own | `MINIMUM`, `LOW`, `MEDIUM`, `HIGH`, `MAXIMUM`, for zstd and gzip only, so set the algorithm first. `withoutCompressionLevel()`, or `null`, clears it: do it before switching to `SNAPPY` or `NONE`. It isn't in the metadata, because readers don't need it |
| `withEncodingAlgorithm` | `NONE` | `BASE64`, or the experimental `ASCII85`. Compressed bytes always need one, so `NONE` becomes Base64 (URL-safe, unpadded) |
| `withChecksumAlgorithm` | `MD5` | `SHA256`, `NONE` |
| `withSkipCompressionWhenLarger` | `true` | `false` sends the compressed body even when it's no smaller |
| `withMaxDecodedPayloadBytes` | 16 MiB | Any positive `int`, in bytes: see [Size limit](#size-limit) |

**`checksumValidationEnabled(false)`** is required on any client that receives bodies to decode. Otherwise the SDK compares SQS's MD5 of the body as it travelled with the restored one, and fails. It also turns off the SDK's checks of attributes and sends.

**Checksums detect accidents, not attackers.** Anyone who can send to the queue can send a matching checksum, or none. Use the queue's policy to control who can.

**ASCII85** turns four bytes into five characters, where Base64 turns three into four, so it's usually a little smaller. It's meant for sqs-codec on both ends, not for other ASCII85 tools: [how it works](ascii85.md).

## What happens to a message

**On send**, the interceptor compresses, encodes and adds a checksum, as you set it up. By default, if compressing and encoding doesn't make the body smaller, it sends the original, with the checksum. Encoding alone is always applied. A message that already has `x-codec-meta` isn't encoded again: the interceptor checks it as on receive and sends it unchanged, so a relay can [forward it](#forwarding-a-message).

**On receive**, it asks SQS for `x-codec-meta`, decodes the body and checks it against the length and checksum in the metadata, if they are there. The decoded body must be valid UTF-8. A message without the attribute passes through untouched.

**One refused message fails the whole receive**, up to ten messages. The codec deletes nothing, so they can come back after the visibility timeout. A redrive policy moves them to a dead-letter queue. SQS uses each message's receive count for redrive, even when a different message failed decoding.

## Size limit

A tiny compressed message can expand to gigabytes. `maxDecodedPayloadBytes` stops it: whatever the message claims, decoding fails with `DecompressedPayloadTooLargeException` when it passes the limit. The sender's `l` is checked after decoding and never lowers the decode limit.

- **It covers sends too.** An interceptor set to compress or encode refuses a larger body before SQS sees it, because consumers with the same limit would refuse it. In a batch, the whole batch fails. This applies even if the body would have gone out uncompressed.
- **Keep every consumer's limit at least as large as its producers'.**
- **It doesn't cover** bodies that are neither compressed nor encoded. Their size isn't checked.
- **`DecompressedPayloadTooLargeException` doesn't tell you the real size.** Raising the limit may not be enough.
- **On zstd-jni's 32-bit native builds, keep it at 1 GiB or less.** Over that, decoding any zstd message fails, even a small one. So does the check of an already encoded one on send.
- **It isn't a memory limit.** Ten messages can decode to ten times as much, before buffers, `String` copies and concurrent receives.

Two details about memory:

- **Zstd** compresses in one pass, with a buffer about the size of the body, and can't take a body close to 2 GiB. On receive it accepts a frame's window up to the limit, rounded up to a power of two and never less than 1 KiB. A larger one is usually [refused](#upgrading-to-070), even if the body would fit.
- **Snappy** states its decoded length up front. A length over the limit is refused before the memory for the decoded body is reserved.

## Attributes

Everything a reader needs travels in one String attribute, `x-codec-meta`:

```text
v=1;c=zstd;e=base64;h=md5;s=t2tngCwK9b7C9eqVQunqfg;l=12
```

| Key | Meaning | On send | On receive |
| --- | --- | --- | --- |
| `v` | [Version](#metadata-versions) | `1` | Required: `1` or `1.<minor>` |
| `c` | Compression: `zstd`, `gzip`, `snappy`, `none` | Always | Missing means `none` |
| `e` | Encoding: `base64`, `ascii85`, `none` | Always | Required. `none` only when `c=none` |
| `h` | Checksum algorithm: `md5`, `sha256`, `none` | Always | Missing means `none` |
| `s` | Checksum of the original body, in URL-safe Base64 without padding | Unless `h=none` | Required, and not blank, when `h` names a checksum. Refused when `h=none` |
| `l` | Length of the original body, before compressing, in UTF-8 bytes | When compressed | Optional. A usable value must match the decoded length. Ignored when `c=none` |

If compression, encoding and checksum are all `none`, there is no attribute. Metadata that says so is refused.

**Writing it yourself?**
- Pairs are `key=value`, separated by `;`, in any order. Keys and algorithm names ignore case, and spaces around keys and values are trimmed.
- A repeated key is refused. An unknown key is ignored.
- Compare checksums in their unpadded form: padding isn't removed for you.
- Always write `l` when you compress: the length of the original body, not of the compressed or encoded one. A trimmed `l` that `Integer.parseInt` reads as non-negative must match the decoded length, and a missing or unusable `l` is treated as absent.

**Attribute limit:** SQS allows 100 message attributes [in its commercial and GovCloud (US) Regions](https://aws.amazon.com/about-aws/whats-new/2026/12/amazon-sqs-100-message-attributes/), and `x-codec-meta` counts as one. A message with too many fails before it's sent, and its whole batch with it. Producers and relays on 0.6.2 or earlier refuse more than 10, SQS's previous limit, so keep to 10 on any path that still uses them or may roll back to them. Receiving has no such check.

**Size:** a message's body and its message attributes, `x-codec-meta` included, share SQS's 1 MiB limit, and a batch shares it among all its messages. A queue can set a lower one. Message system attributes don't count. sqs-codec leaves size checks to SQS, which rejects a batch over the combined limit and can report individual entry failures in a successful response.

### Metadata versions

After trimming, `v` must be `1` or `1.<minor>`, where the minor is `0` or an ASCII decimal number without a leading zero. This version writes `1` and reads every `1.<minor>` as `1`.

**What a new minor may do.** Add only what older `1.x` readers can ignore: they must still accept the message, recover the same body and check it with the rules they know. A new algorithm, or a reader that refuses what earlier ones accepted, doesn't qualify. While sqs-codec is 0.x, its release notes explain such a change, rather than a new major version.

**What a later reader may do.** Require a minimum minor, where `1` counts as `1.0`. It then accepts every minor from there to 2147483647, so don't write a larger one. Before a consumer starts requiring one, every message that can still reach it must meet it, including those that come through a relay or a redrive. This version requires none.

**Before a `1.<minor>` message is sent,** by a writer, a relay or a redrive, every consumer that may receive it must accept it. 0.6.0 and later do. 0.5.x refuses it.

### Forwarding a message

**Encoded, as it came:** receive it without the interceptor, asking SQS for `x-codec-meta` and any other attribute you need, and keep its body and attributes as they are.

**Received through the interceptor:** if the body was compressed or encoded, it's now decoded, but `x-codec-meta` is still there. Remove that attribute before you send it, or the codec treats the body as still encoded.

`CodecMetadataAttributeHandler.applyTo` writes `v=1` and drops keys it doesn't know. `CodecConfiguration.version()` also reports only the major, so look for minors in the raw attribute.

## Error handling

Every message the codec refuses fails with a `CodecException`, usually one of these subtypes:

| Exception | What went wrong |
| --- | --- |
| `UnsupportedCodecMetadataException` | `x-codec-meta` is malformed, lacks `v` or `e`, has a repeated key or an unsupported version, or says `none` to everything |
| `UnsupportedAlgorithmException` | Unknown compression, encoding or checksum name |
| `InvalidPayloadException` | The payload encoding is invalid or the decoded bytes are invalid UTF-8 |
| `CompressionException` | It doesn't decompress, or its length doesn't match `l` |
| `DecompressedPayloadTooLargeException` | Refused by the [size limit](#size-limit). It extends `CompressionException`, so catch it first |
| `ChecksumValidationException` | The checksum is missing or doesn't match, or there is one with `h=none`. `detail()` gives the missing key, `s`, and is `null` in the other cases |
| `UnavailableAlgorithmException` | The JVM doesn't offer the checksum's algorithm, on receive or on send |

**Exception messages can repeat the sender's text,** line breaks included and as long as the metadata itself. Limit and escape them if you log them and don't trust every sender.

Too many attributes is a plain `CodecException`. Once the metadata is read and the body decoded, the checks run in this order: `l`, the checksum, then UTF-8.

**On receive, the SDK wraps it** (checked by running it with AWS SDK 2.61.6 for `SqsClient`, and in the source of 2.57.13 for `SqsAsyncClient`). `SqsClient` throws an `SdkClientException`. With `SqsAsyncClient` the future fails, so `join()` throws a `CompletionException` and `get()` an `ExecutionException`. Look for the codec's exception among the causes:

```java
try {
    ReceiveMessageResponse response = client.receiveMessage(request);
} catch (SdkClientException e) {
    Throwable cause = e;
    while (cause != null && !(cause instanceof CodecException)) {
        cause = cause.getCause();
    }
    if (cause == null) {
        throw e; // not from the codec
    }
    // handle the CodecException
}
```

**On send, it isn't wrapped** (checked with 2.57.13). `SqsClient` throws the codec's exception itself, and `SqsAsyncClient`'s future fails with it as the cause. Nothing reaches SQS.

**Wrong settings fail when you set them.** A non-positive limit throws `IllegalArgumentException`, a null algorithm throws `NullPointerException`, and a level for Snappy or `NONE` throws `UnsupportedAlgorithmException`.

**Not from the codec:** a send without a body can fail with `NullPointerException`. JVM errors such as `OutOfMemoryError` pass through.

## Upgrading to 0.7.0

When zstd's streaming decoder refuses a frame because its window (the history it needs to decode) exceeds what `maxDecodedPayloadBytes` allows, 0.7.0 reports that refusal, however small the body is. 0.6.x retried with a one-step decoder. **This doesn't affect zstd frames written by sqs-codec 0.6.x or 0.7.0** when the reader's limit admits the original body and its native build supports that limit. It can affect those of:

- **0.5.x with zstd.** At the default 16 MiB limit, only its `MAXIMUM` level: it can ask for 128 MiB for a few bytes. At lower limits, other levels too.
- **Other software** that writes zstd with a large window.

One refused message fails the whole receive, or a relay's send. So before upgrading any consumer or relay:

1. **Stop writing them:** upgrade the 0.5.x producers that compress with zstd, and check the frames that other software writes.
2. **Drain the ones that remain** with the version that reads them today, including delayed and in-flight messages, dead-letter queues and replays. A 0.6.x relay forwards them as they came, so it doesn't convert them.

**Can't do it yet?** Stay on 0.6.x. Raising the decoded-payload limit to 128 MiB also lets 0.7.0 read these legacy frames. It lets any encoded or compressed body decode to that size. For each of these legacy frames being decoded, zstd reserves about 128 MiB of virtual memory outside the Java heap, even if the body is only a few bytes. How much becomes resident depends on the pages touched and the operating system. Allow for concurrent decodes when sizing the process.

A frame that also declares its decoded size may still be read, because zstd can then decode it straight into the output. Those of 0.5.x don't declare it, except an empty one. Don't count on it.

## Upgrading from 0.5.x

Going to 0.7.0? [Its checks](#upgrading-to-070) apply too: drain with 0.5.x or 0.6.x what 0.7.0 refuses.

Producers and consumers can move to 0.6.x, or back, in any order, once the messages they read pass the checks below. Both versions write `v=1` on fresh sends, and relays preserve the incoming version.

### Before upgrading a consumer or a relay

0.6.x refuses some messages that 0.5.x accepted, and one of them fails the whole receive, or a relay's send. Check retained messages, and what 0.5.x clients keep sending:

- A compressed or encoded body decodes to valid UTF-8, within `maxDecodedPayloadBytes`.
- On a compressed message, `l` is the real length. 0.5.x ignored a wrong one. A missing or unreadable one is still accepted.
- `v` is exactly `1` or `1.<minor>`. 0.5.x wrote `1`, so only metadata from other software can fail this.

Raising the limit helps only with size. For the rest, pause producers and drain those messages with 0.5.x consumers, or correct and replay them.

### FIFO queues with content-based deduplication

SQS deduplicates by body, and 0.6.x can compress the same body with zstd into different bytes than 0.5.x. If an event is sent again through the other version within five minutes, it can be delivered twice. The same goes for rolling back.

Before the change, start sending an explicit `MessageDeduplicationId`, the same for the first send of an event and all its retries. Or let pending retries finish on the version that started them.

### What changes for producers

- **Size:** a producer configured to compress or encode refuses an original body whose UTF-8 byte length exceeds its configured limit, which defaults to 16 MiB. If you need more, raise the limit on producers and consumers together.
- **`l` is always written when compressing.** It counts toward SQS's message size, so a message that was already near the limit can go over.
- **Zstd can compress to a different size** than in 0.5.x, even if you already wrote `l`. Check the final size of messages and batches near SQS's limit, and the per-entry results of batches.
- **API:** 0.5.x's public method signatures are still there. `withIncludeRawPayloadLength(boolean)` and the three-argument `CodecMetadataAttributeHandler.forOutbound` are deprecated and ignore their flag. `forOutbound` also refuses any version but `1`. Every built-in compressor still declares `decompress(byte[])`, deprecated too, and it now stops at 16 MiB. So does the one your own compressor inherits, unless it overrides it.
- **Your own `Compressor`** must implement `decompress(byte[], int)` to compile. An already compiled one throws `AbstractMethodError` if that method is called; the interceptor never calls it.

### Rolling a consumer back to 0.5.x

Every message that can still reach it must be readable by 0.5.x. Count retained, delayed and in-flight messages, dead-letter queues and replays.

- None may have a `v=1.<minor>`. 0.6.x never writes one, but its relays forward those of other software or a later version.
- Zstd frames from other software must decode with 0.5.x. Test them with it, especially those with a large window.

## Development

`./gradlew check` runs the tests (the integration tests need Docker), Checkstyle, Spotless and coverage. `./gradlew pitest` runs mutation testing without the `integration` tests, fails below 95 % and writes to `build/reports/pitest`. A pull request needs CI's `Build` and `PIT` to merge.

The library targets Java 17 and is built with JDK 25. Pull requests also get the [leanish-development](https://github.com/leanish/leanish-development) supply-chain check. The tests on JDK 17 and 21 are a separate workflow, `testing-legacy-jdk.yml`: publishing runs it, and you can run it by hand, but pull requests don't.

**Publishing:** run `publishing-github.yml` by hand, from the `vX.Y.Z` tag for a release or from `main` for a SNAPSHOT. After the tests, it uses [java-conventions' publishing workflow](https://github.com/leanish/java-conventions/blob/main/docs/reference.md#plugin-project-ci-maintainers). To try a build locally, use `./gradlew publishToMavenLocal`; plain `publish` also targets GitHub Packages.
