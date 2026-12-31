# Release validation

How each release since 0.6.0 and its candidates were checked: what each reviewer added, the rough cost per model, and the evidence
from real runs, including the checks after publishing. Known limitations are in `docs/coverage-gaps.md`.

Reviewers, by role:
- **Haiku:** Claude Haiku sub-agents, read-only, each checking one area: claims, a checklist, or gaps.
- **Sol:** Codex reviews. Sol A reviews correctness, Sol B scope, and Sol C claims and docs, each in its own thread.
- **Astra:** a Codex model that challenged the earlier reviews on 0.6.0's rc.5 and rc.6, 0.6.2's rc.1, 0.6.4's
  rc.1 and 0.7.0's rc.1.

Claude Opus implemented the changes and settled the findings with the reviewers. It sent the Haiku findings it
dismissed to Sol to confirm.

The usage table covers the logged Haiku, Sol and Astra reviews. Codex input is mostly cached thread context, so its
uncached share is given too. No prices are applied.

## 0.7.0 - 2026-12-31

One candidate, `v0.7.0-rc.1` at `d6de1e9`, compared with the deployed `v0.6.4`; the release is `v0.7.0` at `45520f2`. It
drops the one-step retry for zstd frames whose window the streaming decoder refuses. ASCII85 encoding allocates less
(#267).
No public signature or message format changed. The full change was reviewed four times before the candidate was cut. Each
of the first three rounds found one blocker, fixed in #269, #270 and #271. The release PR (#272) changed only the version,
the CHANGELOG heading and the two documented versions.

### What each reviewer added

- **Haiku** reviewed claims, a checklist and possible gaps in each round. The round 2
  review recorded the misleading window diagnostic as a minor finding, and round 3 rated it a blocker. A standalone probe
  later verified that a frame declaring its size can still be read.
- **Sol** reviewed everything from `v0.6.4` in a new thread each round, before seeing Haiku's findings:
  - Round 1: the upgrade guide suggested raising the limit to 128 MiB without saying what that costs in memory.
  - Round 2: the same suggestion isn't enough for other software's frames, which can have larger windows. The guide now
    says to stay on 0.6.x instead.
  - Round 3: the new exception message pointed to the limit's setting even when no limit can admit the window.
  - Round 4: no blocker.
- **Astra** continued round 4's thread: no blocker. It read the zstd-jni versions that 0.5.x used and confirmed that
  0.5.x's non-empty frames don't declare their size.

### Rough cost per model

| Reviewer | Calls | Input tokens | Of which uncached | Output tokens |
| --- | --- | --- | --- | --- |
| Sol, four rounds | 4 reviews, 6 follow-ups | 9.33M | 0.55M | 51K |
| Astra, round 4 | 1 review | 1.33M | 0.15M | 6K |
| Sol, before the rounds | 2 calls on #267 | 1.34M | 0.16M | 4K |

The twelve Haiku reviews used 602K tokens, input and output together.

### Real runs

- **rc.1**
  - `./gradlew clean build pitest publishToMavenLocal` on JDK 25 passed: 464 tests, none skipped, including the 9
    LocalStack integration tests. PIT detected 290 of 293 mutations, one of them by timing out.
  - `test` with the JDK 17 and JDK 21 properties: 464 tests each, none skipped or failed.
  - A consumer called the interceptor directly with 40 synthetic messages. The candidate's 40 are identical byte for byte
    to the published 0.6.4's, and each version read the other's.
  - Through LocalStack queues, 0.5.1, 0.6.4 and the candidate each sent 14 messages, one per setting. The candidate read
    all of them except 0.5.1's zstd `MAXIMUM`, which it refused as documented. 0.6.4 read all of 0.5.1's and the
    candidate's.
  - The same consumer's over-limit send and receive, and a receive with a damaged body, were refused. It could send 100
    attributes in total, but not 101, and received 100.
  - On `main`, Build, PIT, CodeQL, the dependency graph and `supply-chain` passed.
- **Before the candidate:** a frame with a 128 MiB window that declares its size was read at a 5-byte limit, and the same
  frame without its size was refused at 5 bytes and 16 MiB, and read at 128 MiB.
- **The release itself:**
  - #272's `clean check` passed locally with the same 464 tests, and all its CI checks passed.
  - On the merge commit, Build, PIT, CodeQL, the dependency graph and `supply-chain` passed.
  - The publish from `v0.7.0` (Actions run 52907600111) passed its JDK 25 build and its JDK 17 and 21 tests, then staged
    and uploaded the publication.
  - The consumer resolved 0.7.0 from GitHub Packages. The 40 messages it wrote are identical to the candidate's and to
    0.6.4's, 0.6.4 read them, and 0.7.0 read 0.6.4's on JDK 17. The queue test, the refusals and the attribute limit gave
    the same results as rc.1's.
  - The published 0.7.0 POM differs from the published 0.6.4 POM only in the project version.
- **Not exercised:** live AWS, FIFO delivery, a batch near SQS's size limit, async receive end to end, and the release with
  an older AWS SDK.

## 0.6.4 - 2026-12-31

One candidate, `v0.6.4-rc.1` at `0a50950`, compared with the deployed `v0.6.3`; the release is `v0.6.4` at `f5afe46`. No
public signature or message format changed. It upgrades zstd-jni, snappy-java and the AWS SDK (#261), checks encoded messages
in one place and documents every setting (#263), tests against messages that the published 0.6.3 wrote (#262), and
corrects what 0.7.0 will refuse (#264). The release PR (#265) changed only the version, the CHANGELOG heading and the two
documented versions.

### What each reviewer added

- **Haiku** reviewed the candidate's claims, a checklist and possible gaps. It raised no blocker. Its doubts about default
  compression levels, duplicate ids and removed tests were settled against the code, and Sol confirmed them. It found that
  0.6.3's gaps cited one issue too many for its Netty warnings.
- **Sol** reviewed everything from `v0.6.3` in a new thread, before seeing Haiku's findings: no blocker. It asked for the
  reference to name the AWS SDK version of the newest receive check.
- **Astra** continued Sol's thread: no blocker. It closed Sol's open question on the new `supply-chain` version by reading
  what changed in it, withdrew Sol's finding on the README, and pointed out that snappy's Java fallback hadn't been run.
  It then was, below.

### Rough cost per model

| Reviewer | Calls | Input tokens | Of which uncached | Output tokens |
| --- | --- | --- | --- | --- |
| Sol, rc.1 | 1 review, 1 follow-up | 2.61M | 0.12M | 11K |
| Astra, rc.1 | 1 review | 1.63M | 0.14M | 4K |
| Sol, before rc.1 | 3 calls on the plan and #262 to #264 | 2.32M | 0.08M | 9K |

The three Haiku reviews of the candidate used 168K tokens, input and output together.

### Real runs

- **rc.1**
  - `./gradlew clean build pitest publishToMavenLocal` on JDK 25 passed: 472 tests, none skipped, including the 9
    LocalStack integration tests. PIT detected 294 of 297 mutations: 292 killed and 2 timed out.
  - `test` with the JDK 17 and JDK 21 properties: 472 tests each, none skipped or failed. The first JDK 21 run couldn't
    connect to Testcontainers' cleanup container, so its integration tests didn't start; the full rerun passed.
  - A consumer called the interceptor directly with the 40 synthetic messages used for 0.6.3. The candidate's 40 are
    identical byte for byte to the published 0.6.3's, and each version read the other's.
  - With snappy-java's Java fallback forced (`org.xerial.snappy.purejava`), one of the four snappy messages had different
    bytes, as the CHANGELOG warns. The candidate and 0.6.3 both read all 40, and the fallback read 0.6.3's.
  - The same consumer's over-limit send and receive, and a receive with a damaged body, were refused. It could send 100
    attributes in total, but not 101, and received 100.
  - On `main`, Build, PIT, CodeQL, the dependency graph and `supply-chain` passed.
- **The release itself:**
  - #265's `clean check` passed locally with the same 472 tests, and all its CI checks passed.
  - On the merge commit, Build, PIT, CodeQL, the dependency graph and `supply-chain` passed.
  - The publish from `v0.6.4` (Actions run 52866356609) passed its JDK 25 build and its JDK 17 and 21 tests, then staged
    and uploaded the publication.
  - The consumer resolved 0.6.4 from GitHub Packages. The 40 messages it wrote are identical to the candidate's and to
    0.6.3's, 0.6.3 read them, and 0.6.4 read 0.6.3's on JDK 17. The refusals and the attribute limit were the same as
    rc.1's.
  - The published 0.6.4 POM differs from the published 0.6.3 POM only in the project version and the zstd-jni and
    snappy-java dependency versions.
- **Not exercised:** live AWS, FIFO delivery, a batch near SQS's size limit, async receive end to end, and the release with
  an older AWS SDK.

## 0.6.3 - 2026-12-27

Four candidates, compared with the deployed `v0.6.2`; the release is `v0.6.3` at `051ff0c`. One behavior changed: messages
can carry up to 100 message attributes, up from 10 (#238). The rest is a shorter README with a new reference, comments,
tests, and build upgrades. Sol did the last review in Astra's place, by the owner's decision.

| Candidate | Commit | Why the next candidate was cut |
| --- | --- | --- |
| rc.1 | `f257ab6` | The owner asked to release on java-conventions 0.7.3 (#252, #253). No review ran on it. |
| rc.2 | `80f4712` | The rewritten docs had lost size limits and metadata rules that 0.6.2's README gave (#254). |
| rc.3 | `9bdacd9` | They had also lost length, version and upgrade rules (#255). |
| rc.4 | `c3f492e` | No blocker remained: released. |

The release PR (#256) changed only the version, the CHANGELOG heading and the two documented versions.

### What each reviewer added

- **Haiku** reviewed claims, checklist items and evidence gaps on rc.2, rc.3 and rc.4. It raised no blocker and flagged
  several documentation gaps, including the missing statement that compression level stays out of the metadata. Sol
  confirmed that the ASCII85 reader's behavior was unchanged and that the interceptor uses only built-in compressors.
- **Sol** identified documentation omissions that led to rc.3 and rc.4. The unprimed rc.4 review compared the full
  v0.6.2 README with the new docs, verified the candidate evidence and found no release blocker.
- **Sol**, in the last rc.4 review, found that the draft release notes promised compatibility with older consumers too
  broadly. Only 0.6.1 and 0.6.2 had been tested at 100 total attributes, and 0.4.0 could not decode ASCII85. The notes
  were narrowed before publication.

### Rough cost per model

| Reviewer | Calls | Input tokens | Of which uncached | Output tokens |
| --- | --- | --- | --- | --- |
| Sol, rc.2 | 1 review, 1 follow-up | 3.79M | 0.16M | 16K |
| Sol, rc.3 | 1 review, 1 follow-up | 3.53M | 0.17M | 18K |
| Sol, rc.4 | 2 reviews, 1 follow-up | 5.78M | 0.18M | 19K |
| Sol, before rc.2 | 4 calls on the preparation and #252 | 1.84M | 0.14M | 10K |

The nine Haiku reviews used 366K tokens, input and output together.

### Real runs

- The rc.2 and rc.3 logs show the same PIT totals and consumer outcomes as rc.4. The first rc.2 supply-chain scan
  stopped after an HTTP 429 while looking up the java-conventions plugin marker POM. The rerun passed.
- **rc.4**
  - `./gradlew clean build pitest publishToMavenLocal` on JDK 25 passed: 467 tests, none skipped, including the 9
    LocalStack integration tests. PIT detected 301 of 304 mutations: 299 killed and 2 timed out.
  - `test` with the JDK 17 and JDK 21 properties: 467 tests each, none skipped or failed.
  - A consumer called the interceptor directly with the 40 synthetic messages used for 0.6.2. The published 0.6.2 read
    the candidate's 40 and the candidate read 0.6.2's 40, all equal to the originals. Both sets are identical byte for
    byte.
  - The same consumer's over-limit send and receive, and a receive with a damaged body, were refused.
  - In direct interceptor calls, rc.4 accepted 99 application attributes plus its own in single and batch sends and
    refused 100 application attributes. With its own attribute enabled, 0.6.2 refused 10 application attributes. The
    0.6.1 and 0.6.2 interceptors both recovered the original body from a message carrying 100 total attributes.
  - The generated POM equals 0.6.2's except for the version, with one license.
  - On `main`, Build, PIT, CodeQL, the dependency graph and `supply-chain` passed.
- **The release itself:**
  - #256's `clean check` passed locally with the same 467 tests, and all its CI checks passed.
  - On the merge commit, Build, PIT, CodeQL, the dependency graph and `supply-chain` passed.
  - The publish from `v0.6.3` (Actions run 52112559282) passed its JDK 25 build and its JDK 17 and 21 tests, then staged
    and uploaded the publication.
  - The consumer resolved 0.6.3 from GitHub Packages. The 40 messages it wrote are identical to the candidate's, 0.6.2
    read them, and 0.6.3 read 0.6.2's on JDK 17. The published POM differs from 0.6.2's only in the version.
  - Direct calls to the published 0.6.3 interceptor reproduced rc.4's three refusals and its outbound attribute
    boundary. Its receive interceptor recovered the original body from a message carrying 100 total attributes.
- **Not exercised:** live AWS, FIFO delivery, a batch near SQS's size limit, async receive end to end, and the release with
  an older AWS SDK.

## 0.6.2 - 2026-12-22

One candidate, `v0.6.2-rc.1` at `f0282f8`, compared with the deployed `v0.6.1`; the release is `v0.6.2` at `5300867`. No
Java source changed: the release upgrades zstd-jni to 1.6.0-2 for
[CVE-2026-124851](https://www.cve.org/CVERecord?id=CVE-2026-124851), and build and test tools (#230 and #232). The
release PR (#233) changed only the version and the CHANGELOG heading.

### What each reviewer added

- **Haiku** (claims, checklist, gaps): no blocker. It found that the CHANGELOG left out the Mockito upgrade, which was
  added after the release. Its other findings were rebutted with evidence, already documented, or left as limits of the
  evidence.
- **Sol**, unprimed: no blocker. It found that the messages saved by the two versions are identical byte for byte,
  decoded 38 of the 40 on its own (all but the two snappy ones), and corrected how the PIT result was reported: 300
  mutations killed and 3 timed out, not 303 killed.
- **Astra**, last review: no blocker. It decoded all 40, with their checksums and declared lengths, and counted how many
  were really compressed. It also checked the zstd version in the native libraries of all 18 platforms, in both jars.

### Rough cost per model

| Reviewer | Calls | Input tokens | Of which uncached | Output tokens |
| --- | --- | --- | --- | --- |
| Sol | 1 review | 3.71M | 0.15M | 19K |
| Astra | 1 review | 1.72M | 0.17M | 6K |

The three Haiku reviews used 110K tokens, input and output together.

### Real runs

- **rc.1**
  - `./gradlew clean build pitest publishToMavenLocal` on JDK 25 passed: 427 tests, none skipped, including the 8
    LocalStack integration tests. PIT detected 303 of 306 mutations, counting timeouts.
  - `test` with the JDK 17 and JDK 21 properties: 427 tests each, none skipped or failed.
  - A consumer called the interceptor directly with 40 synthetic messages: 10 configurations by 4 payloads. The
    published 0.6.1 read the candidate's 40 and the candidate read 0.6.1's 40, all equal to the originals. 21 of them
    used zstd, 3 gzip and 2 snappy; the other 14 were sent uncompressed, some by configuration and some because the
    compressed and encoded body wasn't smaller.
  - The same consumer's over-limit send and receive, and a receive with a damaged body, were refused with the expected
    exceptions.
  - On `main`, Build, CodeQL and the dependency graph passed. PIT passed on its second attempt; the first got an HTTP
    429 from Maven Central. `supply-chain` failed: see `docs/coverage-gaps.md`.
- **The release itself:**
  - #233's `clean check` passed locally with the same 427 tests, and all its CI checks passed.
  - On the merge commit, Build, PIT, CodeQL and the dependency graph passed; `supply-chain` failed with the same 24
    advisories.
  - The publish from `v0.6.2` (Actions run 50999504705) passed its JDK 25 build and its JDK 17 and 21 tests, then staged
    and uploaded the publication.
  - The consumer resolved 0.6.2 from GitHub Packages, with zstd-jni 1.6.0-2. The 40 messages it wrote are identical to
    the candidate's, 0.6.1 read them, and 0.6.2 read 0.6.1's on JDK 17. The three refusals behaved as on rc.1.
- **Not exercised:** live AWS, FIFO delivery, the candidate with an older AWS SDK, and a frame that triggers the CVE.

## 0.6.1 - 2026-11-22

Two candidates, from `v0.6.0`; the release is `v0.6.1` at `8ad5ea4`. The owner asked for the usual review of a patch
rather than an exhaustive pass, with no Astra: rc.1 had three Haiku reviewers and an unprimed Sol review, and rc.2 a
Sol check of its changes in the same thread.

| Candidate | Date | Why the next candidate was cut |
| --- | --- | --- |
| rc.1 | 2026-11-22 | Reviewers asked for narrower wording in comments, test text and a README example; rc.2 changed no production code. |
| rc.2 | 2026-11-22 | No blocker remained: released. |

Three changes on `main` went into the release: #218, #219, and the gzip fix for
[GHSA-37pv-8c5v-wqvw](https://github.com/leanish/sqs-codec/security/advisories/GHSA-37pv-8c5v-wqvw), merged from the
advisory's temporary private fork in [`d5e124a`](https://github.com/leanish/sqs-codec/commit/d5e124a).
rc.2's tree is the same as `main`'s just before the release PR (#220), which changed only the version and the
CHANGELOG headings.

### What each reviewer added

- **#218 and #219, before the candidates** (Sol on the plan and the diffs, Haiku on the diffs):
  - Sol found that the `serialVersionUID` first pinned came from a jar built at an earlier commit, not from the
    published 0.6.0 jar. The constant and its test pin the published jar's value.
  - Sol asked for evidence that PIT's worker JVMs run on the requested JDK. A verbose PIT run with the JDK 17 property
    showed every worker on Corretto 17.0.19.
  - Sol sharpened the wording for custom `Compressor` classes and the zstd retry-exhaustion message.
  - Haiku found that the publish queue keeps up to 100 waiting runs, not every one, and an awkward sentence in the
    CHANGELOG's Security wording. Sol agreed with Claude's dispositions of the Haiku findings it dismissed.
- **rc.1**
  - All three Haiku reviewers and Sol asked for the PIT evidence on JDK 17 to be repeated on the candidate. The rerun
    showed all 22 worker `java.home` lines on Corretto 17.0.19.
  - All three Haiku reviewers and Sol asked for narrower wording in comments and test text, which rc.2 made, for the
    cooldown between the package and the advisory: rc.1's `GzipMembers` class Javadoc gave the stack rationale and a
    test comment sized its fixture to an SQS body. rc.2 narrowed the Javadoc, dropped that comment and raised two
    tests' member counts from 39,000 to 50,000.
  - Sol found that the member loop refuses a valid gzip member followed by a header that parses, followed by missing
    or truncated data or trailer, which 0.6.0 on JDK 17 and 21 could accept depending on where that tail fell in its
    buffer. Claude recommended treating it as non-blocking (only a hand-built or damaged payload has that shape, and
    it's refused, not decoded wrongly), and rc.2 kept the strict refusal on purpose. `docs/coverage-gaps.md` records it.
  - Sol found that a README example's comment missed the new retry-exhaustion refusal, fixed in rc.2.
  - Claude dismissed Haiku findings already settled in #218 and #219 (snappy advisory records, zstd wording); Sol
    agreed with those dispositions.
- **rc.2**
  - Sol confirmed that rc.2 made exactly the agreed edits, with no production code change.

### Rough cost per model

| Reviewer | Calls | Input tokens | Of which uncached | Output tokens |
| --- | --- | --- | --- | --- |
| Haiku, #218 and #219 | 3 reviews | 1.52M | - | 78K |
| Haiku, rc.1 | 3 reviews | 1.30M | - | 72K |
| Sol | 7 calls, 6 with recorded usage | 9.64M | 0.64M | 96K |

Haiku's 2.82M input is 2.40M cache reads, 0.42M cache writes and about 200 ordinary input tokens.

### Real runs

- **rc.1**
  - `./gradlew clean build pitest` on JDK 25 passed: 427 tests across 15 suites, none skipped, including the 8
    LocalStack integration tests. PIT detected 303 of 306 mutations, counting timeouts.
  - `test` with the JDK 17 and JDK 21 properties: 427 tests each, none skipped or failed. `pitest` with the JDK 17
    property detected 303 of 306 mutations as well.
  - A fresh consumer resolved the candidate from Maven local only. Calling the interceptor directly, checksum-only,
    gzip and zstd messages round-tripped, and over-limit fresh sends were refused by the code-unit pre-check and by the
    byte check.
  - A gzip harness decoded a synthetic payload of 39,000 empty gzip members (780,000 bytes) on Corretto 17.0.19,
    21.0.11 and 25.0.1 with the default thread stack: the published 0.6.0 jar threw `StackOverflowError` on each, and
    the candidate's jar decoded 0 bytes.
  - The private fork ran no CI, so hosted CI ran on `main` after the fix was merged.
- **rc.2**
  - The same build on JDK 25 and the tests on JDK 17 and 21 passed, with the same counts.
  - Its jar's 46 class files were byte-identical to rc.1's; the consumer run and the JDK 17 PIT run weren't repeated.
- **On `main` after the gzip fix's merge, before the release PR:** hosted CI passed (Build, PIT, CodeQL, supply-chain,
  dependency graph).
- **The release itself:**
  - #220's `clean check` passed: 427 tests across 15 suites, including the 8 LocalStack integration tests, with no
    skips. CI passed on #220 and on the merge commit.
  - The publish from `v0.6.1` passed its JDK 25 build and its JDK 17 and 21 tests, then staged and uploaded the
    publication. GitHub accepted `queue: max`.
  - A fresh consumer resolved `io.github.leanish:sqs-codec:0.6.1` from GitHub Packages only. The same round trips and
    both refusals behaved as on rc.1.
- **Not exercised:** live AWS and FIFO delivery. The cross-version LocalStack runs weren't repeated, since 0.6.1
  changes no wire format.

## 0.6.0 - 2026-11-22

Six candidates, from `v0.5.1`. Tags are lightweight; the release is `v0.6.0` at `691c621`.

| Candidate | Commit | Date | Why the next candidate was cut |
| --- | --- | --- | --- |
| rc.1 | `3f9e9ba` | 2026-11-19 | Writing `v=2` left mixed-role clients with no safe upgrade order. |
| rc.2 | `5e033e0` | 2026-11-19 | Legacy zstd `MAXIMUM` messages were refused at the default limit; reflective lookups of `decompress(byte[])` broke. |
| rc.3 | `fba66d6` | 2026-11-20 | Strict UTF-8 validation held a payload-sized `char[]`. |
| rc.4 | `06b9a30` | 2026-11-21 | Fresh sends could enqueue messages that the same configuration refuses on receive. |
| rc.5 | `0fefe04` | 2026-11-21 | The upgrade guide missed FIFO content-based deduplication; the Guava entry overclaimed. |
| rc.6 | `bf864c7` | 2026-11-22 | No blocker remained after settlement: released. |

Between the candidates, the fixes landed through #208–#213. 0.6.0 is rc.6 plus two changes. The release PR changed
the version and the CHANGELOG heading (#214). #215 removed the expired release-age exception for zstd-jni `1.5.7-28`,
whose seven-day wait had ended.

### What each reviewer added

- **rc.1**
  - Sol's blocker: writing `v=2` left clients that both send and receive, across queues, with no upgrade order that
    works.
    - A first fix that let senders keep writing `v=1` (#207) was closed.
    - The owner decided instead that fresh sends that emit codec metadata write `v=1`, and fresh compressed sends also
      write `l` (#208). Readers accept canonical `1.<minor>` (#209).
  - Sol also found the limit above 1 GiB on zstd-jni's 32-bit native builds, which rc.2 took up.
  - Sol found that the new publishing path had no staging evidence. A staging run in settlement showed the
    expected 25-file inventory. Sol corrected a stale publisher pin in the records, and recorded two limitations: strict
    version spelling and the publish queue.
  - All three Haiku reviewers spotted the snappy-java version gap in the CHANGELOG.
    - The claims and checklist reviewers spotted the zstd-jni version steps.
    - The claims reviewer spotted the Checkstyle baseline and the dead-letter-queue wording.
    - The gap-hunter first flagged that fresh sends weren't checked against the decode limit. That was dismissed then
      as documented, and became a blocker in rc.4.
- **rc.2**
  - Sol A found the reflection regression: `getDeclaredMethod("decompress", byte[].class)` failed on the built-in
    compressors. Sol A also found gaps in the evidence: no candidate publish or legacy-JDK run, and the cross-version
    runs only as a summary.
    - Saved transcripts closed the cross-version gap, and legacy-JDK runs closed the JDK gap. Registry publication
      stayed a separate check at release time.
    - Sol A first rated the 32-bit limit from rc.1 as blocking. The owner deferred it, and it was recorded rather than
      fixed.
  - Sol B independently made legacy `MAXIMUM` frames its main scope issue: they were refused at the default limit,
    because 0.5.x declares a 128 MiB window for them. Sol B also raised the separate window-versus-output-budget
    question. Sol A rated the `MAXIMUM` refusal a rollout blocker too.
  - #210 restored the four `decompress(byte[])` declarations and added a bounded one-step retry. Sol A challenged the
    first plan, which allocated the full limit up front, and that led to a small first buffer with bounded growth.
  - Haiku and Sol both noticed that `defaultInterceptor()` now returned a new instance on each call. rc.5 restored
    0.5.x's shared instance.
  - Haiku found the snappy comment for an unreachable branch, and a bomb test whose assertion matched two messages.
  - Sol C corrected the wording on the decode bounds, the SDK's MD5 check, and CI.
- **rc.3**
  - Sol A elevated the full-buffer UTF-8 allocation, first raised on rc.2, to a blocker. The decoded byte array and a
    temporary `char[]` together took about three times the decoded size, so a valid message under the limit could
    exhaust a small heap. #211 switched validation to a fixed-size buffer.
  - Settlement re-rated Sol A's other blocker, the extra output buffer of one-pass zstd compression, as non-blocking.
    It's documented as a trade-off.
  - Sol B called out the 32-bit record and what custom `Compressor` implementers need.
  - Sol C found the buffered-window shortcut, what disabling the SDK's MD5 check also turns off, and migration wording.
  - Haiku found timeout, `l`-assertion and fixture gaps in the tests, which #211 closed.
- **rc.4**
  - Sol A found three blockers:
    - A fresh send could enqueue a message that receivers with the same limit refuse. #212 refuses such sends before
      compressing or encoding.
    - The cross-version runs didn't show which native zstd-jni each process loaded. The run notes added resolved
      per-version runtime classpaths.
    - The new publishing path had no real run. A SNAPSHOT was published and resolved from a fresh consumer.
  - Sol A also found that the added constructor changed `CompressionException`'s computed serialization ID. #212 pins
    0.5.1's ID.
  - Sol B prompted a new 0.5.0 run matrix and backed restoring the shared default interceptor, which #212 did.
  - Haiku prompted a real send probe with sync and async SDK clients.
  - The fix review overturned a claim that the Lombok-generated `withMaxDecodedPayloadBytes` was missing.
  - Sol C contributed documentation corrections. Some test and behavior gaps were left as known limitations.
- **rc.5**
  - Astra identified what the different zstd bodies mean for FIFO queues. That 0.6.0's bodies differ from 0.5.x's for
    the same payload had been observed since rc.1. Astra saw that on queues with content-based deduplication, a
    resubmission through the other version's writer can be delivered twice.
  - Astra also elevated Sol C's Guava finding to a blocker. The CHANGELOG's Guava entry claimed a build-tool fix
    broader than the evidence: it covered Error Prone and Checkstyle, while an older Guava remained a Spotless input.
    The publication descriptors declare no Guava dependency.
  - #213 added FIFO cutover guidance and narrowed the Guava entry; runtime behavior didn't change.
  - Sol A re-rated its own 2 GiB compression-ceiling finding as non-blocking, and Astra concurred.
  - Sol B traced how the three rc.4 blockers were closed.
  - Haiku found that rc.5 had lost the corrupt-payload tests without `l`, which #213 restored. The fix review caught
    caveats that still had to attach to the upgrade and rollback claims.
- **rc.6**
  - No blocker remained after settlement.
    - Sol A withdrew its blocker ratings for PIT ignoring the test-JDK property and for the publish queue. The queue was
      already known from rc.1 and settled in rc.5.
    - Astra re-rated the retry-exhaustion message as non-blocking, keeping it as a defect.
  - Haiku confirmed that the zstd-jni release-age exception had expired, and supplied a scan run after the expiry. That
    led to #215, a follow-up that was already planned.
  - Haiku raised the custom-compressor issue, which Sol A refined into a source-compatibility omission. Haiku also
    raised the test-name and Javadoc issues.
  - Sol A and Astra rebutted Haiku's claim that the legacy readers hadn't read rc.6's one-pass zstd: the runs show both
    did.
  - Sol B identified a possible length check before the UTF-8 conversion. It also noted that the summaries of earlier
    candidates established the main fixes, but not the closure of each unnamed rc.4 and rc.5 finding.
  - Sol C separated seven wording corrections in the published text from corrections to the run notes.
  - The remaining public limitations are in `docs/coverage-gaps.md`.

### Rough cost per model

| Reviewer | Calls | Input tokens | Of which uncached | Output tokens |
| --- | --- | --- | --- | --- |
| Haiku, candidate reviews | 36 reviews | 29.9M | - | 1.22M |
| Haiku, fix-PR and PR-text reviews | 30 reviews | 26.1M | - | 1.10M |
| Sol | 65 logged calls, 64 with recorded usage | 137.4M | 4.9M | 520K |
| Astra | 3 calls (rc.5, and two rounds on rc.6) | 4.7M | 0.23M | 21K |

Haiku's 56.0M input is 49.0M cache reads, 7.0M cache writes and about 3K ordinary input tokens.

Per candidate:
- **Haiku:** 3 to 7 reviews of each candidate, with about 3M to 7M input and 150K to 250K output.
- **Sol:**
  - rc.1: 7.4M input and 28K output, in one thread.
  - rc.2 to rc.6: three threads each, with about 17M to 26M input and 75K to 91K output per candidate. Sol A's rc.2 to
    rc.5 threads also reviewed the fix PR for the next candidate.
- **rc.1's redesign:** 15.4M of the Haiku fix-PR input, and 27.8M of Sol design review.

### Real runs

These were on rc.6 unless noted.
- **Full check:** `./gradlew clean check pitest publishToMavenLocal` passed: 390 tests across 14 suites, none skipped,
  including the 8 LocalStack integration tests. PIT detected 238 of 240 mutations; the two survivors were the same as
  in rc.5.
- **Cross-version sends and receives**, on LocalStack 4.14.0 standard queues with synthetic bodies:
  - 0.5.0 and 0.5.1 read rc.6's messages in all seven ordinary configurations, and rc.6 read theirs. That covers zstd
    at the default and `MAXIMUM` levels, gzip, snappy, checksum-only and both encodings.
  - rc.6 also read 0.5.1's messages sent without `l`.
  - The tiny forced-zstd probes returned the expected short text.
  - rc.6 accepted a hand-built `v=1.3` message that 0.5.1 refused.
- **zstd frames:** the captured fixtures differed in framing.
  - rc.6's small and ordinary frames were single-segment, with a content size that implies their window. The unit tests
    also cover an 8 MiB one-pass frame, which has a separate window descriptor.
  - 0.5.x's frames declared 2 MiB or 128 MiB windows and no content size.
  - That difference is behind the FIFO note.
- **Refusals:** rc.6 refused zstd and gzip bombs, `v=2`, and invalid UTF-8. A real SDK client pointed at LocalStack
  refused fresh sends over the limit, single and batch, before they reached the queue.
- **Binary compatibility:** selected calls compiled against 0.5.1 ran on rc.6, some checked only by length. The
  sorted `javap` member listings matched rc.5's.
- **Legacy JDKs:** the legacy-JDK workflow passed on the rc.6 tag, on JDK 17 and 21.
- **Not repeated on rc.6:**
  - the relay forwarding a pre-encoded message without `l`, recorded on rc.2 to rc.5;
  - the two tiny-frame cases for the legacy readers that were covered only on rc.5 (rc.6 repeated one per reader);
  - the SNAPSHOT publish and consumer resolution, on rc.5.
- **The release itself:**
  - #214's `clean check` passed: 390 tests across 14 suites, including the 8 LocalStack integration tests, with no
    skips.
  - The publish from `v0.6.0` checked a 25-file inventory and uploaded the jar, sources, Javadoc, POM and module
    metadata, verifying each upload by reading it back.
  - A fresh consumer resolved `io.github.leanish:sqs-codec:0.6.0` from GitHub Packages. Calling the interceptor
    directly, gzip, zstd and checksum-only messages round-tripped, and an over-limit send was refused.
- **Not exercised:** live AWS, FIFO delivery, and an async receive. Async receive was checked against the SDK 2.57.13
  source only; the SDK probe exercised sync and async send refusal.
