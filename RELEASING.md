# Releasing Chronel

## Development snapshots

Keep the parent version and all three module references on `0.1.0-SNAPSHOT` while preparing the first release.
Enable [SNAPSHOTs for the namespace](https://central.sonatype.org/publish/publish-portal-snapshots/) and set the
repository secrets `CENTRAL_USERNAME` and `CENTRAL_PASSWORD` from a Central Portal token.

On pushes to `main`, the [snapshot workflow](.github/workflows/snapshot.yml) runs the full verification suite, then
deploys the parent, cron library and starter to Central Portal Snapshots. It can also be started manually on `main`.
See [installation](docs/en/installation.md) for consumer configuration.

## Stable releases

The [manual workflow](.github/workflows/release.yml) builds one tagged revision with JDK 25. It removes the snapshot
suffix in the runner workspace, submits the libraries for validation on Maven Central and creates a draft on GitHub.
Both destinations require a final review.

| Destination                                 | Contents                                                                                                                               |
|---------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| Maven Central under `io.github.robsonkades` | `chronel-parent` POM, `chronel-cron` and `chronel-spring-boot-starter` with POMs, binaries, sources, Javadoc, signatures and checksums |
| GitHub Releases                             | The same six library JARs with signatures, the executable demo, `SHA256SUMS` and [release notes](RELEASE_NOTES.md)                     |

## Configure publishing once

1. Confirm access to the [Central Portal namespace](https://central.sonatype.org/register/namespace/)
   `io.github.robsonkades` and generate a [user token](https://central.sonatype.org/publish/generate-portal-token/).
2. Make the public signing key available to [Maven Central](https://central.sonatype.org/publish/requirements/gpg/).
   Keep its private key and passphrase out of the repository.
3. Configure the following GitHub Actions secrets. The release job can use repository secrets. To restrict signing to
   trusted tags, place the signing secrets in the `release` environment and restrict deployments to tags matching `v*`.

| Secret                 | Value                                                                                    |
|------------------------|------------------------------------------------------------------------------------------|
| `CENTRAL_USERNAME`     | Username from the Central Portal token                                                   |
| `CENTRAL_PASSWORD`     | Password from the same token                                                             |
| `MAVEN_GPG_KEY`        | Complete ASCII-armored private signing key, including the header, footer and line breaks |
| `MAVEN_GPG_PASSPHRASE` | Passphrase for the signing key                                                           |

## Verify the candidate locally

Keep the parent version, module parent references, README, documentation examples and release notes in sync. From the
repository root, run `bash ./mvnw -B clean verify` or `.\mvnw.cmd -B clean verify` on Windows. No publishing credentials
are required.

For a signed rehearsal, use a disposable checkout and set the stable version first with
`./mvnw versions:set -DnewVersion=0.1.0 -DgenerateBackupPoms=false`. Supply the two `MAVEN_GPG_*` variables through your
local secret manager. Run `./mvnw -B -Prelease clean deploy` or `.\mvnw.cmd -B -Prelease clean deploy` on Windows. The
profile signs with the [Maven GPG plugin](https://maven.apache.org/plugins/maven-gpg-plugin/sign-mojo.html) and defaults
to local bundling for stable versions. Check `target/central-publishing/central-bundle.zip` for the three POMs and six
library JARs. The demo must be absent. Maven also installs the build in the local repository.

## Prepare version 0.1.0

First commit and push the reviewed sources and workflow to the default branch. When staging the wrapper for the first
time on Windows, use `git add --chmod=+x mvnw` so Unix users can run it directly. On the release commit, confirm that
`git status --short` is empty. Then run the following commands with an authenticated GitHub CLI.

```sh
git tag -a v0.1.0 -m "Chronel 0.1.0"
git push origin v0.1.0
gh workflow run release.yml --ref v0.1.0
```

The [workflow dispatch](https://docs.github.com/en/actions/how-tos/manage-workflow-runs/manually-run-a-workflow) checks
the tag against the parent version. Only the workflow enables upload with `-Dcentral.skipUpload=false`.
The [Central publishing plugin](https://central.sonatype.org/publish/publish-portal-maven/) waits for validation with
automatic publishing disabled. The workflow then uses [GitHub CLI](https://cli.github.com/manual/gh_release_create) to
prepare the draft from the same build.

## Review and publish

1. Inspect the validated deployment in [Central Portal](https://central.sonatype.com/publishing/deployments). Check the
   coordinates and files before approving publication. A published version cannot be replaced.
2. Confirm that the starter and cron library resolve from Maven Central in a clean consumer project.
3. Review the [GitHub draft](https://github.com/robsonkades/chronel/releases), download the JARs and `SHA256SUMS` into
   one directory, and run `sha256sum -c SHA256SUMS`. Try the demo using the release notes, then publish the draft.

If the workflow stops after submission, inspect both destinations before retrying. Drop an unwanted pending deployment
before resubmitting. Never submit a version that has already been published.
