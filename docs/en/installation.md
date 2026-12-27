# Add Chronel to a Spring Boot application

[Documentation](README.md) · [Português (Brasil)](../pt-BR/installation.md)

## Add the dependency

Add the starter to your application's `pom.xml`. Maven resolves the release from Central.

```xml
<dependency>
    <groupId>io.github.robsonkades</groupId>
    <artifactId>chronel-spring-boot-starter</artifactId>
    <version>0.1.0</version>
</dependency>
```

### Optional development builds

To try a development build, use the `-SNAPSHOT` version from the [parent POM](../../pom.xml) and add this repository
under `<project>`. Run `mvn -U verify` to check for a newer snapshot.

```xml
<repositories>
    <repository>
        <id>central-snapshots</id>
        <url>https://central.sonatype.com/repository/maven-snapshots/</url>
        <releases><enabled>false</enabled></releases>
        <snapshots><enabled>true</enabled></snapshots>
    </repository>
</repositories>
```

To build from source instead, use JDK 25 and run `./mvnw -pl chronel-spring-boot-starter -am install` or
`.\mvnw.cmd -pl chronel-spring-boot-starter -am install` on Windows from the Chronel root.

## Configure the application

Import the scheduling API from `io.github.robsonkades.chronel.scheduler`. If you use JPMS for the standalone cron
library, declare `requires io.github.robsonkades.chronel.cron;`.

Provide a JDBC driver and a Boot-managed data source. The starter uses
`JdbcTemplate` for every scheduler operation and the application's Jackson mapper.
It requires neither entity scanning nor `@EnableScheduling`. A host application
using JPA must declare its own JPA dependency. Use the same data source and
transaction manager for Chronel and the application writes that must commit together.
Chronel rejects writes on auto-commit connections. With Spring's JDBC and JPA
transaction managers it also checks that the transaction owns the queue connection.

## Install the queue

For a step-by-step procedure, see [manual installation, Flyway and Liquibase](database-migrations.md).

Run one installer for your database and queue layout. Use the standard scripts
below for queue-wide ordering. For 32 lanes, choose the
[SQL Server striped script](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-striped.sql)
or
the [MySQL striped script](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-striped.sql)
instead. Never run both layouts on the same queue. The starter leaves schema
initialization to the host. The demo initializes H2 by default and SQL Server with the [`sqlserver` profile](demo.md#local-sql-server).

| Installer                                                                                                                        | Acquisition with `chronel.acquisition=auto`                                                                          | Tested configuration         |
|----------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------|------------------------------|
| [PostgreSQL](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-postgresql.sql) | SKIP LOCKED and UPDATE FROM VALUES. Optional completion batches and indexed registry                                 | PostgreSQL 16.16             |
| [MySQL](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql.sql)           | InnoDB SKIP LOCKED and batch update in one transaction                                                               | MySQL 8.0.46                 |
| [SQL Server](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver.sql)  | Ordered TOP selection with UPDLOCK, READPAST, READCOMMITTEDLOCK and a JDBC batch update. Optional completion batches | SQL Server 2025 with RCSI on |
| [Embedded H2](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-h2.sql)        | SELECT FOR UPDATE and JDBC batch update                                                                              | H2 2.5.252                   |

See [acquisition modes and queue layouts](databases.md) for the optional registry and striped layouts.
After installation, [register your handlers](scheduling.md) and verify that your application can submit a task.
