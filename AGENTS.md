# AGENTS

This repo is a Java library that encodes/decodes SQS payloads via an AWS SDK v2
execution interceptor.

## Commands
- `./gradlew check` (tests, checkstyle, spotless, jacoco)

Integration tests use LocalStack and require Docker.
Always run `./gradlew check` after each code change.

## Conventions
- Java target is JDK 17.
- Toolchain comes from `java-conventions` (default compile/runtime JDK 25).
- CI (`ci.yml`) runs full `build` on JDK 25.
- Legacy runtime checks (`testing-legacy-jdk.yml`) run tests on JDK 17 and 21, and can be run manually or are required by publishing.
- Tests use AssertJ assertions.
- Keep responsibilities well-separated; avoid mixing concerns in the same class.
- Keep attribute keys in `CodecAttributes`.
- Use `MessageAttributeUtils` for reading/writing `MessageAttributeValue`s.
- Codec metadata is written to `x-codec-meta` using `v/c/e/h/s/l` keys; keep the format stable and update docs/tests when changing it.
- `SqsCodecInterceptor` defaults: compression `NONE`, checksum `MD5`.
- When compression is not `NONE` and encoding is `NONE`, the compressed binary bytes are encoded as unpadded URL-safe Base64.
- When adding algorithms, update the enum, the codec tests, and the interceptor tests.
- JSpecify + NullAway handle nullability, so prefer explicit nullability annotations over defensive null-checks in internal code.
- Keep null-checks at boundaries (external inputs, SDK responses, IO).

## Versions and releases
- Between releases, `main` carries the next version with `-SNAPSHOT`; change `version` only in release or version-only PRs.
- Before tagging the first candidate, compare the README and `docs/reference.md` with what changed since the previous release, and fix them in their own PR. Repeat it for what a later candidate changes.
- A release PR only drops `-SNAPSHOT`, turns `CHANGELOG.md`'s `## Unreleased` into the version and date, and moves the version in the install snippets (README and `docs/reference.md`) to the one about to be published; until then they name the latest published one (`DocumentedVersionTest` compares them with the newest release in `CHANGELOG.md`); the `vX.Y.Z` tag goes on its merge commit, and `publishing-github.yml` is dispatched from that tag (`gh workflow run publishing-github.yml --ref vX.Y.Z`). Publishing it on Maven Central is a person's last step ([how](docs/maven-central.md)): never do it unasked.
- Right after publishing, a PR that only starts the next development version (`X.Y.(Z+1)-SNAPSHOT`) and adds a new `## Unreleased` heading; if a feature or breaking change needs a higher number, a separate version-only PR moves the SNAPSHOT before the release PR.
