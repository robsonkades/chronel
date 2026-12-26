# Javadoc and source layout

[Documentation](README.md) · [Português (Brasil)](../pt-BR/development.md)

## GraalVM Native Image

Use GraalVM for JDK 25 with Native Image and a C/C++ toolchain. On Windows set `JAVA_HOME` to GraalVM, add its `bin`
directory to `PATH` and install the Visual Studio C++ build tools with the Windows SDK. Run these commands from the
repository root.

```powershell
.\mvnw.cmd -Pnative "-DquickBuild=true" -pl chronel-demo -am clean package
.\chronel-demo\target\chronel-demo.exe --server.address=127.0.0.1 --server.port=18080
```

On Linux or macOS use `./mvnw -Pnative -DquickBuild=true -pl chronel-demo -am clean package` and run
`./chronel-demo/target/chronel-demo` with the same arguments. Keep the executable alongside its generated libraries. For
an optimized build omit `-DquickBuild=true`.

The Maven profile `-Pnative` runs [Spring AOT processing](https://docs.spring.io/spring-boot/maven-plugin/aot.html) and
compiles the demo. Spring selects beans at build time. The default Spring profile is `pools`. To include other examples,
set `SPRING_PROFILES_ACTIVE` before building and use the same profiles at startup. The Spring profile `native` selects a
JDK executor. It does not compile an executable.

Check `GET /actuator/health`, then use `POST /invoices/1001/send` and poll `GET /deliveries/{id}` with the returned ID
until `deliveredAt` is populated. This exercises JSON binding and worker execution on H2.

Chronel registers the input types of `@ChronelTask` handlers during AOT processing. For programmatic `Task.OneTime`
beans, add `@RegisterReflectionForBinding(YourPayload.class)` to the configuration class, as
in [AccountTasks](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/taskbeans/AccountTasks.java).

## API documentation

From the repository root, use JDK 25 to generate the English Javadoc and check warnings.

```powershell
.\mvnw.cmd -pl chronel-spring-boot-starter -am verify
```

On Linux or macOS, run `./mvnw -pl chronel-spring-boot-starter -am verify`.
Open the generated files locally after `BUILD SUCCESS`.

| Reference              | Local entry point                                                              |
|------------------------|--------------------------------------------------------------------------------|
| Starter API            | `chronel-spring-boot-starter/target/reports/apidocs/index.html`                |
| Starter implementation | `chronel-spring-boot-starter/target/reports/implementation/apidocs/index.html` |
| Cron parser            | `chronel-cron/target/reports/apidocs/index.html`                               |

During `package`, both libraries attach a `-sources.jar` and a `-javadoc.jar` in their respective `target/` directories.
Surefire writes test results to each module's `target/surefire-reports/` directory.
The starter reference covers `io.github.robsonkades.chronel.scheduler` and
`io.github.robsonkades.chronel.scheduler.exception`.
Start with `ChronelScheduler` for submission
and control, `Schedule` for timing rules, and `ChronelProperties` for worker settings.
Implementation packages stay out of the published API.
The separate implementation report includes private members.
The [starter package guide](../../chronel-spring-boot-starter/src/main/java/io/github/robsonkades/chronel/scheduler/package-info.java)
contains usage examples.

## Source layout

The public API and Boot wiring stay
in [io.github.robsonkades.chronel.scheduler](../../chronel-spring-boot-starter/src/main/java/io/github/robsonkades/chronel/scheduler).
The internal packages can change independently of that API.

| Package                                                                                                                                            | Responsibility                                                                                |
|----------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------|
| `internal.registry`                                                                                                                                | Discover annotated methods and task beans, resolve typed inputs and invoke handlers           |
| `internal.worker`                                                                                                                                  | Register recurring schedules, poll, dispatch, renew leases and coordinate grouped completions |
| `internal.persistence`                                                                                                                             | Own worker transactions, JDBC state transitions, parameter binding and result mapping         |
| [`internal.persistence.query`](../../chronel-spring-boot-starter/src/main/java/io/github/robsonkades/chronel/scheduler/internal/persistence/query) | Define shared SQL and database-specific statements                                            |
| `internal.metrics`                                                                                                                                 | Collect worker, scheduler and database metrics with Micrometer                                |

`TaskStore` owns transaction boundaries, retries and lease expiry. It uses
`TaskGateway` for database operations. `TaskGatewayFactory` selects the
implementation once from the JDBC metadata. `JdbcTaskGateway.acquire` keeps
the lock and heartbeat steps in order across dialects. Each implementation
supplies its own locking and update operations. `PostgresTaskGateway`, `SqlServerTaskGateway` and `MySqlTaskGateway`
(striped mode) expose grouped completion through `TaskGateway.Batch`.

Each database's SQL, including its clock query, lives in `PostgresQueries`,
`MySqlQueries` or `SqlServerQueries`. `Membership` publishes the indexed registry
for all dialects. `StandardSql` holds shared
statements and the locking fallback used by H2. Schema
installation scripts remain separate from runtime queries.

### IntelliJ IDEA inspections

For SQL resolution in tests, create an H2 DDL data source from
[
`schema-h2.sql`](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-h2.sql).
In the Java *Unused declaration* inspection, add `io.github.robsonkades.chronel.scheduler.ChronelTask`
and `io.github.robsonkades.chronel.scheduler.ChronelScheduled` to the entry point annotations. The registry
invokes those methods reflectively. Both settings are local to the IDE project.

The demo receives `chronel-cron` transitively through the starter, where
`Schedule.cron` uses the parser. The demo has no direct dependency to remove.

See the [benchmarks](benchmarks.md) for details on how Chronel was tested under load.
