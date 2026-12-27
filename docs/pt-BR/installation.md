# Integre o Chronel a uma aplicação Spring Boot

[Documentação](README.md) · [English](../en/installation.md)

## Adicione a dependência

Adicione o starter ao `pom.xml` da aplicação. O Maven baixa a versão publicada do Maven Central.

```xml
<dependency>
    <groupId>io.github.robsonkades</groupId>
    <artifactId>chronel-spring-boot-starter</artifactId>
    <version>0.1.0</version>
</dependency>
```

### Versões de desenvolvimento opcionais

Para testar uma versão de desenvolvimento, use a versão com sufixo `-SNAPSHOT` do [POM pai](../../pom.xml) e adicione
este repositório dentro de `<project>`. Execute `mvn -U verify` para buscar um snapshot mais recente.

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

Se preferir compilar o código localmente, use o JDK 25 na raiz do Chronel. Execute
`./mvnw -pl chronel-spring-boot-starter -am install` ou `.\mvnw.cmd -pl chronel-spring-boot-starter -am install` no
Windows.

## Configure a aplicação

Importe a API de agendamento de `io.github.robsonkades.chronel.scheduler`. Se usar JPMS com a biblioteca de cron avulsa,
declare `requires io.github.robsonkades.chronel.cron;`.

Forneça o driver JDBC e uma fonte de dados gerenciada pelo Spring Boot.
O starter usa `JdbcTemplate` e o mapper Jackson da aplicação. Dispensa a busca por entidades e `@EnableScheduling`.
Se a aplicação usar JPA, declare essa dependência separadamente.

Para confirmar o envio da tarefa e as alterações de negócio na mesma transação, use a mesma fonte de dados e o mesmo
gerenciador de transações.
O Chronel rejeita gravações em conexões com confirmação automática. Com os gerenciadores JDBC e JPA do Spring, também
verifica se a conexão da fila pertence à transação.

## Instale a fila

Para o passo a passo, consulte [instalação manual, Flyway e Liquibase](database-migrations.md).

Execute **um único script** para o banco e a estrutura escolhidos. Os scripts da tabela ordenam as tarefas em toda a
fila.
Para usar 32 faixas, escolha o script striped
do [SQL Server](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-striped.sql)
ou
do [MySQL](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-striped.sql).
Nunca aplique as duas estruturas à mesma fila. A aplicação é responsável por instalar o esquema. A demo inicializa
o H2 por padrão e o SQL Server com o [perfil `sqlserver`](demo.md#sql-server-local).

| Script                                                                                                                           | Aquisição com `chronel.acquisition=auto`                                                                           | Configuração testada           |
|----------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------|--------------------------------|
| [PostgreSQL](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-postgresql.sql) | SKIP LOCKED e UPDATE FROM VALUES. Registro indexado e conclusões em lote opcionais                                 | PostgreSQL 16.16               |
| [MySQL](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql.sql)           | InnoDB, SKIP LOCKED e atualização em lote na mesma transação                                                       | MySQL 8.0.46                   |
| [SQL Server](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver.sql)  | TOP ordenado com UPDLOCK, READPAST, READCOMMITTEDLOCK e atualização em lote via JDBC. Conclusões em lote opcionais | SQL Server 2025 com RCSI ativo |
| [H2 embarcado](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-h2.sql)       | SELECT FOR UPDATE e atualização em lote via JDBC                                                                   | H2 2.5.252                     |

Consulte os [modos de aquisição e estruturas de fila](databases.md) para usar o registro opcional ou as faixas.
Depois da instalação, [registre os handlers](scheduling.md) e confira se a aplicação consegue enviar uma tarefa.
