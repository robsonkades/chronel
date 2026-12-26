# Install and upgrade the queue schema

[Documentation](README.md) · [Português (Brasil)](../pt-BR/database-migrations.md)

Chronel expects the queue to exist before the first submission or worker startup. The host application owns the schema.
Pick **one** installation method per environment. If Flyway or Liquibase manages the queue, remove the same script from
Spring SQL initialization.

## Choose the layout first

Use the SQL shipped with the starter version you deploy. Start with the standard script unless you have selected a
specific [acquisition mode](databases.md). Run only one layout against a queue.

| Database   | Standard layout                                                                                                                             | Striped layout                                                                                                                                                                     |
|------------|---------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| H2         | [schema-h2.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-h2.sql)                 | Unavailable                                                                                                                                                                        |
| PostgreSQL | [schema-postgresql.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-postgresql.sql) | Unavailable                                                                                                                                                                        |
| MySQL      | [schema-mysql.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql.sql)           | [schema-mysql-striped.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-striped.sql) with `mysql-striped`             |
| SQL Server | [schema-sqlserver.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver.sql)   | [schema-sqlserver-striped.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-striped.sql) with `sqlserver-striped` |

For a standard queue with `registry`, run the [session setup command](databases.md#optional-indexed-registry)
immediately before the installer on the **same connection**. For a versioned migration, include that command in the SQL
file. Ensure the connection closes or its session setting is cleared afterward. Striped scripts already create the
registry.

## Apply manually

1. Verify the database and default schema with the deployment account. Back up an existing queue before applying DDL.
2. Execute the complete script in a database client. Preserve the PostgreSQL procedural block, MySQL session variables
   and prepared statements, or SQL Server conditional blocks. Do not split the file at every semicolon.
3. Run the checks below with the application account. Record the applied script version.

For a disposable H2 application using Spring SQL initialization,
the [demo configuration](../../chronel-demo/src/main/resources/application.properties) selects the packaged resource.

```properties
spring.sql.init.schema-locations=classpath:io/github/robsonkades/chronel/scheduler/schema-h2.sql
```

## Use Flyway

This example assumes Flyway is configured for an empty H2 database. It uses the default classpath location. The
migration was tested with Flyway Core 11.14.1 and H2 2.5.252.

1. Copy `schema-h2.sql` to `src/main/resources/db/migration/V1__chronel_queue.sql` in your application. Choose the next
   unused version if you already have migrations.
2. Run Flyway's `migrate` operation against the intended database, then `validate`. Check that `flyway_schema_history`
   records a successful migration.
3. Run `migrate` again without changing the file. It should apply no new migrations.
   Follow [Flyway's versioned migration rules](https://documentation.red-gate.com/flyway/flyway-concepts/migrations/versioned-migrations)
   for future changes.

For multiple database engines, select a separate migration location for each deployment. Load only the matching script
and include the Flyway database module required by your setup.

## Use Liquibase

For an empty H2 database, put `schema-h2.sql` next to `src/main/resources/db/changelog/chronel.yaml`. Use this file as
the root changelog or include it once from your existing root. The changeset was tested with Liquibase Core 4.23.2 and
H2 2.5.252.

```yaml
databaseChangeLog:
  - changeSet:
      id: chronel-h2-001
      author: app
      dbms: h2
      changes:
        - sqlFile:
            path: schema-h2.sql
            relativeToChangelogFile: true
            splitStatements: true
            stripComments: true
```

Run `update` and check for one `chronel-h2-001` entry in `DATABASECHANGELOG`. A second update should leave the count
unchanged. This [sqlFile configuration](https://docs.liquibase.com/change-types/sql-file.html) is specific to H2. For
another engine, use a separate changeset, the matching SQL and a delimiter strategy tested against its client and
database. The `dbms: h2` filter skips this changeset on other databases.

## Verify the installation

This read-only query should succeed and return no rows, even on a populated queue.

```sql
SELECT task_name, task_id, recurrence, execution_time, picked, paused
FROM chronel_task WHERE 1 = 0;
```

For registry or striped mode, also run `SELECT registry_id, task_name FROM chronel_registry WHERE 1 = 0;`. Inspect the
indexes in the selected script. For SQL Server striped mode, verify `chronel_lane` and permission to use `chronel_turn`.
In staging, submit one test task and check its effect and successful removal. An empty query alone cannot verify writes.

## Upgrade or recover

Compare the deployed schema with the target script and test the difference on a restored copy. The installers can add a
missing `recurrence` column. Rerunning them does not convert a standard queue to striped or correct every index
difference. Use a new versioned change for each upgrade and preserve previously applied migrations.

For an incompatible change, stop producers, let active handlers finish, stop workers and take a consistent backup.
Preserve keys, payloads, schedules and pause state. Compare counts and verify permissions before reopening traffic. If
validation fails, keep the queue offline and apply a tested correction or restore the compatible application and
database together. Reconcile any external effects before replaying work. Dropping the queue destroys pending tasks.

Continue with the [production checklist](production-guide.md).
