# Publishing to Maven Central

GitHub Packages asks for a token even to read a public package; Maven Central doesn't. A release goes to both, from the
same files: `publishing-github.yml` builds them once, uploads them to GitHub Packages, and signs and sends them to Maven
Central, where a person publishes them.

A version on Maven Central can't be changed or deleted, so nothing is published there without that last step.

## Once

In this order: the secrets go in only when nobody else can use them.

1. **The namespace.** Sign in at [central.sonatype.com](https://central.sonatype.com) with GitHub as `leanish`, the user
   that owns this repository. Under *Namespaces*, `io.github.leanish` has to be there and verified: it's this library's
   `groupId`. If it isn't, [Sonatype's guide](https://central.sonatype.org/register/namespace/#github-namespaces) says how
   to verify it.
2. **Who may release.** A workflow in any commit that a `v*` tag names can use the secrets below, and the token can also
   publish. So, in this repository's settings:
   - *Rules → Rulesets*: a tag ruleset for `v*` that restricts creations, updates and deletions, with only whoever may
     release on its bypass list.
   - *Environments*: a `maven-central` environment whose *Deployment branches and tags* allows only the tags `v*`. A
     required reviewer is optional: it decides when a run may use the key.
3. **A signing key for releases only**, without a signing subkey (Maven Central checks signatures with the primary key).
   This asks for a passphrase and creates it:

   ```bash
   gpg --quick-generate-key "leanish releases <5417585+leanish@users.noreply.github.com>" rsa4096 sign 3y
   ```

   Its fingerprint is the 40 characters under the key with today's date (an earlier key has the same name):

   ```bash
   gpg --list-secret-keys "leanish releases"
   ```

   Publish the public key, so Maven Central and whoever downloads the library can find it:

   ```bash
   gpg --keyserver keyserver.ubuntu.com --send-keys <fingerprint>
   ```

   Keep a copy of the secret key and of the revocation certificate `gpg` wrote outside this computer.
4. **A token** for the upload: *Account → Generate User Token*. It's a user name and a password, shown once.
5. **The environment's values**, only there and not as repository secrets:

   | Kind | Name | Value |
   | --- | --- | --- |
   | Secret | `MAVEN_SIGNING_KEY` | `gpg --armor --export-secret-keys <fingerprint>` |
   | Secret | `MAVEN_SIGNING_PASSPHRASE` | the key's passphrase |
   | Secret | `MAVEN_CENTRAL_USERNAME` | the token's user name |
   | Secret | `MAVEN_CENTRAL_PASSWORD` | the token's password |
   | Variable | `MAVEN_SIGNING_FINGERPRINT` | the fingerprint, in uppercase and without spaces |

## Each release

1. Dispatch the workflow from the release's tag, as always: `gh workflow run publishing-github.yml --ref vX.Y.Z`. A
   dispatch from `main` publishes the SNAPSHOT to GitHub Packages and skips Maven Central.
2. When *Send to Maven Central* ends well, Maven Central has checked the files and nothing is published yet. The run's
   summary has the deployment's id.
3. Under [*Deployments*](https://central.sonatype.com/publishing/deployments), find the one with that id, named
   `sqs-codec-X.Y.Z`. Press **Publish** only if the upload to GitHub Packages is green **in that same run**, and nobody
   used *Re-run all jobs* on it. That, like another run, builds the files again, and they could differ from the ones
   already there. **Drop** discards it.
4. It can take a while to show up. Then, from a project with only `mavenCentral()` and no GitHub token, check that
   `io.github.leanish:sqs-codec:X.Y.Z` resolves.

## When something fails

Running the job again uploads again. So, whatever failed after the upload started, first look for the deployment under
*Deployments*, by its id if the log has one, or by its name. If it's there and validated, go on from it; if it failed,
drop it.

- **A wrong key, token or variable:** fix it in the environment and use *Re-run failed jobs*, which repeats only the job
  that failed, with the same files.
- **Maven Central refused the files** (`FAILED`): the log has its reasons. When GitHub Packages already has that version,
  its files can't change any more, so the fix goes in a new version, with its own tag.
- **One registry took the release and the other didn't:** each is a job of its own. *Re-run failed jobs* completes the
  one that's missing.
- **The key or the token leaked:** revoke the token under *Account*, or publish the key's revocation certificate, and
  repeat the steps above with new ones. What's already published stays available, but whoever checks its signature will
  see a revoked key.
