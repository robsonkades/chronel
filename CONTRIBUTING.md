# Contributing to Chronel

Bug reports, documentation fixes, reproducible examples and code changes are welcome. Please read
the [code of conduct](CODE_OF_CONDUCT.md) before participating.

## Choose a starting point

Search [existing issues](https://github.com/robsonkades/chronel/issues) for related work. If you find a match, add a
reproduction or a test case. Otherwise, [open an issue](https://github.com/robsonkades/chronel/issues/new/choose) for a
bug, feature request or documentation problem.

Small fixes can go straight to a pull request. For changes to the public API, queue schema or execution guarantees,
opening a discussion in an issue first helps others identify compatibility risks.

### Private reports

For a suspected vulnerability, contact the maintainer privately using the address
on [the GitHub profile](https://github.com/robsonkades). Use **Chronel security report** as the subject. Include the
affected version, impact and a minimal reproduction using synthetic data. Keep the details out of public issues and pull
requests.

For a conduct concern, follow the [private reporting instructions](CODE_OF_CONDUCT.md#reporting-a-concern).

## Build and test

Fork the repository, clone your fork and create a branch from the latest `main`. Use **JDK 25** and the checked-in Maven
Wrapper. Run commands from the repository root. The default tests use H2 and require no external database or publishing
credentials.

| Goal                                  | Linux or macOS                                    | Windows PowerShell                                    |
|---------------------------------------|---------------------------------------------------|-------------------------------------------------------|
| Verify all modules                    | `./mvnw clean verify`                             | `.\mvnw.cmd clean verify`                             |
| Test cron parsing                     | `./mvnw -pl chronel-cron test`                    | `.\mvnw.cmd -pl chronel-cron test`                    |
| Test the starter and its dependencies | `./mvnw -pl chronel-spring-boot-starter -am test` | `.\mvnw.cmd -pl chronel-spring-boot-starter -am test` |

For an end-to-end example, [run the demo](chronel-demo/README.md) and follow
the [invoice walkthrough](docs/en/getting-started.md). The [development guide](docs/en/development.md) covers source
layout, Javadoc and native builds.

## Make a focused change

- Follow [`.editorconfig`](.editorconfig). Use `final` parameters, `final var` when the type is clear and JSpecify
  annotations for nullable values.
- Give JUnit tests an English `@DisplayName` that describes observable behavior. Use concrete examples and real objects
  where practical. For a bug fix, show that the test fails before the fix and passes afterward.
- For queue changes, check [transaction and recovery behavior](docs/en/execution.md). For dialect-specific SQL, report
  the database version and queue layout you exercised. Call out any databases you could not test.
- For changes to stored payloads or schema, explain what happens to tasks already in the queue and whether users need
  a [migration](docs/en/database-migrations.md).
- Keep public Javadoc and examples in sync. When behavior changes, update the relevant [English](docs/en/README.md)
  and [Brazilian Portuguese](docs/pt-BR/README.md) guides, or flag any translation still needed.

## Open a pull request

Target `main` and describe the problem, the change and how to verify it. Link any related issue. Run `clean verify` for
code changes and include the results or explain what prevented a check. For documentation-only edits, preview the
affected pages and follow the links.

Review the diff for unrelated changes, generated files, credentials and customer data. Keep release tags and publishing
steps separate from contribution builds.
