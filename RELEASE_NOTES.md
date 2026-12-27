Chronel 0.1.0 schedules one-time and recurring work in Spring Boot applications. Workers share a JDBC queue with support
for PostgreSQL, MySQL, SQL Server and H2. This is the first public release.

## Highlights

- Enqueue a task in the same transaction as your application data, or schedule it for a future instant.
- Run recurring jobs with cron, fixed rates or fixed delays. Pause and resume individual customer schedules.
- Control concurrent executions, renew leases and recover work after a worker stops. Handlers should be idempotent
  because a retry can repeat an external effect.
- Monitor execution times, retries and recovery with Micrometer.

## Use the library

Add `io.github.robsonkades:chronel-spring-boot-starter:0.1.0` to a Java 25 application. The starter includes
`chronel-cron`, which is also available separately. Follow the
[installation guide](https://github.com/robsonkades/chronel/blob/v0.1.0/docs/en/installation.md) to create the queue.

If you used an earlier local build, update your imports to `io.github.robsonkades.chronel` and any schema resource paths
to `classpath:io/github/robsonkades/chronel/scheduler/`. The package move leaves the queue schema unchanged.

## Try the examples

Download `chronel-demo-0.1.0.jar` and run
`java -jar chronel-demo-0.1.0.jar --server.address=127.0.0.1 --server.port=18080`.
The demo uses in-memory H2 and resets on restart. Continue at step 2 of
the [invoice walkthrough](https://github.com/robsonkades/chronel/blob/v0.1.0/docs/en/getting-started.md)
or [explore all 14 examples](https://github.com/robsonkades/chronel/blob/v0.1.0/chronel-demo/README.md).
To keep data across restarts, use the
[local SQL Server profile](https://github.com/robsonkades/chronel/blob/v0.1.0/chronel-demo/README.md#run-with-local-sql-server).

`SHA256SUMS` covers every JAR in this release. The library binaries, sources and Javadoc also have detached OpenPGP
signatures.
