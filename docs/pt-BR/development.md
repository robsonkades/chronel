# Javadoc e organização do código

[Documentação](README.md) · [English](../en/development.md)

## Documentação da API

Na raiz do repositório, use o JDK 25 para gerar o Javadoc em inglês e verificar os avisos.

```powershell
.\mvnw.cmd -pl chronel-spring-boot-starter -am verify
```

No Linux ou macOS, execute `./mvnw -pl chronel-spring-boot-starter -am verify`.
Após a mensagem `BUILD SUCCESS`, abra os arquivos locais.

| Referência | Arquivo local |
| --- | --- |
| API do starter | `chronel-spring-boot-starter/target/reports/apidocs/index.html` |
| Implementação do starter | `chronel-spring-boot-starter/target/reports/implementation/apidocs/index.html` |
| Interpretador cron | `chronel-cron/target/reports/apidocs/index.html` |

Na fase `package`, cada biblioteca gera e anexa um `-sources.jar` e um `-javadoc.jar` no diretório `target/`.
O Surefire grava os resultados dos testes em `target/surefire-reports/` de cada módulo.
A referência pública do starter cobre `io.github.robsonkades.chronel.scheduler` e `io.github.robsonkades.chronel.scheduler.exception`.
Comece por `ChronelScheduler` para envio e controle,
`Schedule` para regras de tempo e `ChronelProperties` para os ajustes do worker.
O relatório separado de implementação inclui os pacotes internos e os membros privados.
O [guia do pacote do starter](../../chronel-spring-boot-starter/src/main/java/io/github/robsonkades/chronel/scheduler/package-info.java) traz exemplos de uso.

## Organização do código

A API pública e a integração com o Spring Boot ficam em [io.github.robsonkades.chronel.scheduler](../../chronel-spring-boot-starter/src/main/java/io/github/robsonkades/chronel/scheduler).
Os pacotes internos podem mudar independentemente da API pública.

| Pacote | Responsabilidade |
| --- | --- |
| `internal.registry` | Descobrir métodos anotados e beans de tarefas, resolver tipos de entrada e chamar handlers |
| `internal.worker` | Registrar recorrências, buscar e encaminhar tarefas, renovar reservas e coordenar conclusões agrupadas |
| `internal.persistence` | Controlar transações do worker, mudanças de estado, parâmetros JDBC e mapeamento de resultados |
| [`internal.persistence.query`](../../chronel-spring-boot-starter/src/main/java/io/github/robsonkades/chronel/scheduler/internal/persistence/query) | Definir comandos SQL comuns e específicos de cada banco |
| `internal.metrics` | Coletar métricas do worker, dos agendadores e do banco com Micrometer |

`TaskStore` controla transações, retentativas e vencimento de reservas. Delega as operações no banco a `TaskGateway`.
`TaskGatewayFactory` seleciona a implementação uma vez pelos metadados JDBC.
`JdbcTaskGateway.acquire` preserva a ordem dos bloqueios e dos heartbeats nos diferentes bancos.
Cada implementação fornece as operações próprias de bloqueio e atualização.
`PostgresTaskGateway`, `SqlServerTaskGateway` e `MySqlTaskGateway` (no modo striped) oferecem conclusão agrupada por `TaskGateway.Batch`.

O SQL específico, inclusive a consulta ao relógio, fica em `PostgresQueries`, `MySqlQueries` e `SqlServerQueries`.
`Membership` publica o registro indexado em todos os bancos. `StandardSql` reúne comandos compartilhados e a estratégia de bloqueio usada no H2.
Os scripts de instalação ficam separados das consultas de execução.

### Inspeções no IntelliJ IDEA

Para resolver referências SQL nos testes, crie uma fonte de dados DDL do H2 com [`schema-h2.sql`](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-h2.sql).
Na inspeção Java *Unused declaration*, adicione `io.github.robsonkades.chronel.scheduler.ChronelTask` e `io.github.robsonkades.chronel.scheduler.ChronelScheduled` às anotações de pontos de entrada.
O registro chama os métodos por reflexão. Os ajustes ficam no projeto local da IDE.

A demo recebe `chronel-cron` transitivamente pelo starter,
onde `Schedule.cron` usa o interpretador. A demo não tem dependência direta a remover.

Consulte os [benchmarks](benchmarks.md) para entender como o Chronel foi testado sob carga.
