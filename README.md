# sqs-codec

**Smaller SQS messages. No changes to the code that sends or reads them.**

Add one interceptor to your AWS SDK v2 client. It compresses bodies on the way out and restores them on the way in.

```java
SqsClient client = SqsClient.builder()
        .overrideConfiguration(config -> config.addExecutionInterceptor(SqsCodecInterceptor.defaultInterceptor()
                .withCompressionAlgorithm(CompressionAlgorithm.ZSTD)))
        .checksumValidationEnabled(false)   // required: the SDK would check SQS's MD5 against the restored body
        .build();
```

It works the same with `SqsAsyncClient`. That last setting also turns off the SDK's other SQS checksum checks; sqs-codec verifies its own checksum of the original body instead, on messages that carry one.

## Why use it

- **Fewer billed requests for large bodies.** SQS bills [every 64 KB as a separate request](https://aws.amazon.com/sqs/pricing/).
- **It never makes a body bigger**, unless your settings ask for it. By default, if the compressed and encoded result isn't smaller, the original goes out.
- **Messages describe themselves.** One attribute, `x-codec-meta`, says how to read each body. Messages without it pass through untouched.
- **Bad data stops at the door.** A checksum catches corruption, and a limit on what it unpacks (16 MiB, adjustable) stops a tiny message from expanding without bound.
- **Your choice of trade-off.** Zstd, gzip or Snappy, with levels for the first two.

## Install

```kotlin
dependencies {
    implementation("io.github.leanish:sqs-codec:0.6.4")
}
```

Runs on Java 17 or newer, with the AWS SDK v2 `sqs` module your application already uses. It's published to [GitHub Packages](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-gradle-registry). For local installs, add `https://maven.pkg.github.com/leanish/sqs-codec` to your Gradle repositories and authenticate with your GitHub username and a personal access token (classic) with `read:packages`. [Changelog](CHANGELOG.md).

## Before you turn it on

- **Compression is off by default.** The default interceptor leaves the body as it is and adds an MD5 checksum.
- **Upgrade consumers first.** One without the interceptor sees the compressed text.
- **One bad message fails the whole receive**, up to ten messages. sqs-codec deletes nothing, so it can come back: [configure a dead-letter queue](docs/reference.md#what-happens-to-a-message).
- **A checksum isn't a signature.** It detects accidents, not attackers. Control who can send with the queue's policy.
- **Its metadata takes one message attribute**, and SQS allows 100 in its commercial and GovCloud (US) Regions. Producers and relays on sqs-codec 0.6.2 or earlier refuse more than 10: keep to that [while you may roll back](docs/reference.md#attributes).

## Upgrading from 0.5.x

Clients can move to 0.6.x in any order once their traffic passes a few checks. FIFO queues with content-based deduplication need extra care. Read [the checks](docs/reference.md#upgrading-from-05x), and [what 0.7.0 no longer reads](docs/reference.md#upgrading-to-070).

## Go deeper

- [Reference](docs/reference.md): every default, limit, [attribute](docs/reference.md#attributes) and [exception](docs/reference.md#error-handling)
- [Validation](docs/validation.md): how each release from 0.6.0 on was tested
- [Known gaps](docs/coverage-gaps.md) and [ASCII85](docs/ascii85.md), an experimental encoding

**Contributing:** `./gradlew check` (needs Docker), then `./gradlew pitest`.

[MIT](LICENSE)
