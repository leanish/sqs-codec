# Known limitations

Limitations and evidence gaps that remained when each release shipped, with their impact. Planned fixes are noted where
agreed.

## 0.7.0

Reviewed: the full change from `v0.6.4` to `v0.7.0-rc.1`. `docs/validation.md` lists the reviews and real runs. 0.7.0 is
rc.1 with only release metadata changed. The older entries weren't re-checked one by one against 0.7.0.

- **When zstd reports a frame window as too large, 0.7.0 throws `DecompressedPayloadTooLargeException`.** zstd uses the
  same error code for a window beyond the native build's maximum and a window over the configured limit. For the tested
  log-32 frame, 0.6.4 threw a generic `CompressionException`. Both versions refuse that frame. The message and Javadoc
  cover both causes, while the upgrade guide names only the configured limit.
- **The test for that case assumes a 64-bit native build.** On a 32-bit one it would fail, as other tests already would.
- **The reference says that 0.6.0 and later accept any `1.<minor>`.** That holds up to 0.7.0. A later version may require a
  minimum minor, as the same section explains.
- **The older CHANGELOG entries still name the reference's "Before 0.7.0" section,** which is now "Upgrading to 0.7.0".

## 0.6.4

Reviewed: the full change from `v0.6.3` to `v0.6.4-rc.1`. `docs/validation.md` lists the reviews and real runs. 0.6.4 is
rc.1 with only release metadata changed. The older entries weren't re-checked one by one against 0.6.4.

- **snappy-java's Java fallback was only tried by forcing it** with its own property, on a machine where the native library
  loads. A real failure to load, and its effect on FIFO deduplication, weren't tried.
- **The rc.1 `supply-chain` scan on `main` passed, but it can't see everything.** It skipped repository advisories for 19
  Maven packages because it found no GitHub source repository for them. The 19 did not include zstd-jni or snappy-java.

## 0.6.3

Reviewed: the full change from `v0.6.2` to `v0.6.3-rc.4`, through three reviewed candidates. `docs/validation.md` lists the
reviews and real runs. 0.6.3 is rc.4 with only release metadata changed. The older entries weren't re-checked one by one
against 0.6.3.

- **The supply-chain check is more lenient than at 0.6.2.** The gate moved from 0.11.1 to 0.12.3, whose policy changed.
  An advisory that only a dependency's own repository publishes now gives a warning in two cases:
  - on full scans, such as those on `main`;
  - on PRs that leave the affected version and its locations unchanged, when the advisory is tagged as malware.

  A lookup of reviewed advisories that fails or is inconclusive doesn't qualify for the warning. The check is still not
  required to merge, and publishing doesn't depend on it.
- The full scans of rc.4 and the v0.6.3 merge commit both passed with the same 13 repository-only advisory warnings.
  - Nine are for Netty, which the AWS SDK brings to the tests' runtime classpath (#225, #226, #228 and #229). The
    published POM and Gradle module don't include it.
  - Three are for snappy-java (#249):
    [GHSA-38mq-6x86-f2qc](https://github.com/xerial/snappy-java/security/advisories/GHSA-38mq-6x86-f2qc),
    [GHSA-pj67-9mg6-22fw](https://github.com/xerial/snappy-java/security/advisories/GHSA-pj67-9mg6-22fw) and
    [GHSA-xgqv-gc76-3j76](https://github.com/xerial/snappy-java/security/advisories/GHSA-xgqv-gc76-3j76). They affect
    `SnappyFramedInputStream`, `SnappyInputStream` and `BitShuffle`, which this library doesn't use. 1.1.10.13 fixes them,
    and was still within the seven-day wait for new versions.
  - One is for zstd-jni 1.6.0-2 (#224), explained under 0.6.2.
- **The limit of 100 attributes wasn't tried on live AWS.** The 100-attribute boundary was tested through direct
  interceptor calls. AWS announced the service increase for [commercial and GovCloud
  (US)](https://aws.amazon.com/about-aws/whats-new/2026/12/amazon-sqs-100-message-attributes/), and
  [China](https://www.amazonaws.cn/en/new/2026/amazon-sqs-supports-up-to-100-message-attributes/) Regions. An endpoint
  with a lower limit can now receive a request the previous codec would have rejected locally. In a batch, that endpoint
  may reject the oversized entry while accepting other entries.
- **Test gaps.** Fixed on `main` after 0.6.3 (#259):
  - No test forwards an already encoded message with exactly 100 attributes. It goes through the same validator as the
    tested sends.
  - The test on the documented versions compares them with the CHANGELOG, not with the build's version.
  - With AWS SDK 2.61.4, the sync integration tests find the codec exception in the receive failure's cause chain. They
    leave the exact outer exception type unverified.
- **Texts in the reference to correct.** Fixed on `main` after 0.6.3 (#259):
  - The 32-bit zstd limit affects decoding, including the check of an already encoded message on send. It doesn't affect
    every zstd message.
  - The 16 MiB cap of `decompress(byte[])` applies to the default implementation and the built-in compressors, not to a
    custom one that overrides it.
  - The tests on JDK 17 and 21 are a separate workflow, run by hand or from publishing, not on every PR.
  - The exception table groups missing `v` or `e` and all-`none` metadata under malformed metadata without naming those
    cases. It omits `UnavailableAlgorithmException`.
  - The reference also dropped how to clear a compression level with `null`, that the built-in compressors still declare
    the deprecated one-argument `decompress` method, and that callers can inspect
    `ChecksumValidationException.detail()`.
  - The compression level isn't said to stay out of the metadata, and some detail on memory use while decoding is gone.

## 0.6.2

Reviewed: the full change from `v0.6.1` to `v0.6.2-rc.1`. `docs/validation.md` lists the reviews and real runs. 0.6.2 is
rc.1 with only release metadata changed. No Java source changed since 0.6.1, but zstd-jni did; the older entries weren't
re-checked one by one against 0.6.2.

- **`supply-chain` fails on `main`,** as it has since 2026-12-04, for advisories that only a package's own repository
  publishes. The 24 were already listed in #224 to #229 before the upgrade:
  - 23 are for Netty 4.1.138, which the AWS SDK brings to the tests' runtime classpath (#225 to #229). The published POM
    and Gradle module don't include it.
  - One is for zstd-jni 1.6.0-2
    ([GHSA-gr85-4c6v-vhc8](https://github.com/luben/zstd-jni/security/advisories/GHSA-gr85-4c6v-vhc8)), which it lists
    both as affected and as the fix. The published jar has the synchronization it asks for, and this library uses no
    dictionaries and shares no context between threads.
- **The fix for CVE-2026-124851 wasn't reproduced:** it rests on the zstd version, 1.6.0, that the published jar bundles.
- **The tests' 0.5.x zstd frames are written by the current zstd-jni,** with 0.5.x's settings, not by 0.5.x itself. It was
  already so in 0.6.1.

## 0.6.1

Reviewed: the full change from `v0.6.0` to `v0.6.1-rc.2`, through two candidates. `docs/validation.md` lists the
reviews and real runs. 0.6.1 is rc.2 with only release metadata changed.

- The entries below marked "Fixed in 0.6.1" or "Partly fixed in 0.6.1" changed in this release. The other entries are
  0.6.0 observations; they weren't re-checked one by one against 0.6.1.
- GitHub accepted `queue: max` when 0.6.1 was published; the queueing of several waiting runs wasn't exercised.
- The supply-chain checks still have no merge veto: in the rulesets read after the release, the only required status
  checks are still `Build` and `PIT`.
- Gzip decoding, after the fix for
  [GHSA-37pv-8c5v-wqvw](https://github.com/leanish/sqs-codec/security/advisories/GHSA-37pv-8c5v-wqvw):
  - **A valid member followed by a header that parses, then missing or truncated data or trailer, is refused** with
    `CompressionException`, including when the payload ends right after that header (a malformed or truncated next
    header still ends the stream). 0.6.0 refused it on Corretto 25.0.1; on Corretto 17.0.19 and 21.0.11 it
    could accept such a tail of 18 bytes or fewer when it was already in `GZIPInputStream`'s 512-byte buffer, so the
    outcome depended on where the tail fell. It takes a hand-built or damaged payload: `GzipCompressor` and tools that
    write whole members don't produce it. Claude recommended treating it as non-blocking in the review, and rc.2 kept
    the strict refusal on purpose.
  - **PIT's surviving mutation in `GzipMembers` removes `Inflater::end`,** so the tests don't detect the loss of
    explicit native cleanup. The shipped code does it in a `finally` block, on success and failure.
  - **Reserved gzip FLG bits (5 to 7) aren't rejected:** the member loop ignores them. Whether that matches
    `GZIPInputStream` on the reviewed JDKs is unverified.

## 0.6.0

Reviewed: the full change from `v0.5.1` to `v0.6.0-rc.6`, through six candidates. `docs/validation.md` lists the
reviews and real runs. 0.6.0 is rc.6 with only release metadata and a CI configuration file changed. These remained.
Entries marked "Fixed in 0.6.1" or "Partly fixed in 0.6.1" changed in that release.

### Behavior

- **zstd retry exhaustion reads as a measured size.** Fixed in 0.6.1.
  - When zstd reports that the one-step retry's largest permitted array is too small, `DecompressedPayloadTooLargeException`
    says the payload "exceeds" that array ceiling, which can be below the configured limit.
  - The class Javadoc says this case doesn't establish the decoded size, and neither does the diagnostic, but the
    message reads as a measurement.
  - A corrupt frame with a large declared window can produce it. That was traced from source, not probed.
  - Raising the limit for it can make the retry allocate more or change which exception is reported, while the
    malformed frame is still refused. Nothing is decoded wrongly.
  - Fix: a message specific to retry exhaustion, and a test that tells it apart from a measured streaming overrun.
- **One-pass zstd compression.**
  - **Extra output buffer:** compression holds an output array about the size of the raw payload, even when the result
    is small. The CHANGELOG states it, and it's kept as the cost of frames with small windows.
  - **Input ceiling:** from source, zstd-jni's worst-case output bound exceeds `Integer.MAX_VALUE` from 2,139,127,681
    input bytes, so `compress` fails before compressing. Allocation can fail sooner. That affects direct `compress`
    callers, and interceptors configured with a limit near 2 GiB. 0.5.x streamed into fixed-size chunks.
- **zstd limits over 1 GiB on zstd-jni's 32-bit native builds:** traced from source, not run.
  - There, a configured `maxDecodedPayloadBytes` above 1 GiB asks for a window log of 31, which the native library caps
    at 30, so every zstd decode fails, even of a small frame. The default 16 MiB limit is unaffected.
  - Several tests decode small fixtures with `Integer.MAX_VALUE`, so they'd fail on such a build too.
  - Recorded on the owner's call, with no fix planned.
- **Memory under the decode limit.** The limit bounds decoded bytes, not total heap or native memory. A sufficiently
  high limit also lets zstd's buffered streaming accept windows above the 0.5.1 decoder's 128 MiB default. Actual
  memory use depends on the frame and the decoder path.
- **The fresh-send size check runs after the UTF-8 conversion.** Partly fixed in 0.6.1: for a fresh send configured
  to compress or encode, a body whose UTF-16 code unit count already proves it too large is refused before the
  conversion. Other bodies are still converted before the exact byte check, and earlier entries of a batch can already
  have been processed. In 0.6.0, for a fresh send configured to compress or encode, the check runs after
  `String.getBytes(UTF_8)` and before that entry's payload is processed. It applies even when the body would have been
  sent uncompressed. So the conversion of a huge body can exhaust the heap before the typed refusal, and
  earlier entries of a batch may already have been processed. 0.5.x converted the body the same way. A UTF-16 length
  pre-check could refuse definitely oversized bodies first, as long as it doesn't report the character count as a byte
  count.
- **Unpaired UTF-16 surrogates in fresh sends** are replaced during the UTF-8 conversion, as in 0.5.x. Any checksum or
  `l` the interceptor writes describes the replaced bytes, so they pass the receive side's UTF-8 check.
- **Non-canonical spellings of `v=1`** (`01`, `+1`), which 0.5.x accepted, are refused. The 0.5.x interceptor wrote
  canonical `1` when it created metadata, but it forwarded other spellings unchanged, and other encoders can produce
  them. Such messages in retained or relayed traffic now fail their receive.
- **A gzip member followed by a malformed member header.** After a valid member, the member loop treats a malformed
  or truncated next header as the end of the stream, as `GZIPInputStream` did in 0.6.0 and 0.5.x on the reviewed JDKs.
  That prefix reaches the application if it passes the remaining receive checks: the applicable length and checksum
  checks, the decoded-byte limit and UTF-8 validation.
- **A decoded SDK message keeps its wire metadata.** Only `Message.body()` is replaced, as in 0.5.x, so `md5OfBody` and
  `x-codec-meta` still describe the encoded body. Resending the decoded body with the old codec attributes can fail
  validation, or trigger another decode that changes the delivered body. A relay has two safe options. It can forward
  the original encoded body and attributes together, as [the reference](reference.md#forwarding-a-message) says. Or it
  can send the decoded body as a fresh message without the old codec metadata.
- **ASCII85 output size:** encoding a very large input directly can overflow the encoder's output-size arithmetic.

### Build and release

- **PIT ignores `-PsqsCodec.testRuntimeJdkVersion`.** Fixed in 0.6.1. Since the move to java-conventions 0.7.0, the property sets the
  launcher for `Test` tasks only.
  - The PIT task extends `JavaExec` and uses the conventions' default JDK. So a combined `test pitest` run with the
    property can run tests on one JDK and mutation testing on another.
  - No workflow combines them: the legacy-JDK workflow runs `test` only.
  - The CHANGELOG's "doesn't have JavaExec tasks" is wrong, since the PIT task is one.
- **A SNAPSHOT dispatch can replace a pending release publish.** Fixed in 0.6.1 with `queue: max`; GitHub accepted the
  setting, and the queueing itself wasn't exercised. The publishing workflow's concurrency group is shared by all refs,
  and GitHub kept one pending run per group.
  - With one publish running and a release publish pending, a third dispatch replaces the pending one.
  - The replaced run uploaded nothing and can be dispatched again.
  - Fix: `queue: max`. Before 0.6.1, don't dispatch a SNAPSHOT while a release publish is pending.
- **The supply-chain checks had no merge veto.** In the rulesets inspected for 0.6.0, `Build` and `PIT` were required
  and CodeQL was enforced. `supply-chain / supply-chain` and `supply-chain / cooldown` weren't required, though the
  gate's documentation recommends requiring both. 0.5.1 had no supply-chain workflow, so nothing existing was weakened.
- **The CHANGELOG omits the runner and action-pin changes.** The README names the runner pin. Recorded as a
  documentation preference.

### Tests and evidence

- **Test gaps left open:**
  - The decode-side over-limit tests show rejection. Where decoding stops, and the allocation bounds, were traced from
    source only.
  - The gzip `l` tests check parsing, without all the former reserialization assertions.
  - The fresh-send limit matrix covers gzip, zstd and both encodings, but not snappy or zstd `MAXIMUM`.
  - The malformed UTF-8 tests don't cover surrogate code points, overlong encodings or out-of-range sequences.
  - Two receive cases aren't tested: snappy exactly at the configured limit, and several decoded messages that each fit
    the limit but together exceed it. The existing multi-message test uses one encoded and one plain message.
- **What the runs didn't establish:**
  - Async receive was checked against the SDK 2.57.13 source. Client runs used sync receive, and an SDK probe
    exercised sync and async send refusal.
  - The compatibility harness logs observations for selected ABI calls and queue reads rather than asserting all of
    them.
  - LocalStack exercised standard queues only. Live AWS and FIFO delivery weren't exercised.
  - A dispatch from a wrong ref wasn't run.

### Documentation

These texts claimed more than the code does and needed narrower wording. All were corrected in 0.6.1:

- **Custom compressors:** the upgrade guide describes what happens when a caller uses the new
  `decompress(byte[], int)` on an old binary. It doesn't say that a class written for 0.5.x, with only `compress` and
  `decompress(byte[])`, must now supply or inherit the bounded overload to compile against 0.6.0.
- **zstd window:** the window limit applies when zstd uses buffered streaming. Native zstd can decode some complete
  frames straight into the output buffer without checking it. "Whatever window the frames declare" is too broad for the
  one-step retry, which native frame validation still applies to.
- **"Gigabytes" for gzip:** within SQS's 1 MiB body limit, a gzip payload can't inflate to several gigabytes. The point
  stands that 0.5.x had no limit and could exhaust a consumer's heap.
- **0.5.x zstd frames:** the CHANGELOG and a Javadoc comment describe them categorically. Non-empty frames can omit
  their content size and declare the level's window, but an empty payload's frame can carry its size.
- **0.7.0 migration:** the check before dropping the retry concerns frames whose decoded payload fits the consumer's
  limit. Producer and consumer limits need to stay aligned anyway, since a 0.6.0 producer with a higher limit can
  already write frames a lower-limit consumer refuses.
- **Snappy advisory:** the CHANGELOG's snappy-java entry conflates CVE-2026-90559's own advisory record with the
  repository advisory for the same issue.
- **Error handling:** the README says failures come as `CodecException` subtypes. A send without a body can fail with
  a `NullPointerException` in the fresh-send transformation instead.
- **Deprecated setter:** the README describes `withIncludeRawPayloadLength(boolean)` as if it wrote metadata. It has no
  effect. Fresh compression and both `forOutbound` overloads supply `l`, and a relay can keep a missing `l`.
- **Small corrections:**
  - The test name `fromAttributes_rawLengthIgnoredWithoutCompression` doesn't fit its gzip case, which keeps `l`.
  - A sentence in `ZstdCompressor.compress`'s Javadoc reads badly.
