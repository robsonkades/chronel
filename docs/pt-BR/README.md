# Documentação do Chronel Scheduler

[Repositório](../../README.md) · [English](../en/README.md)

O Chronel agenda tarefas avulsas e recorrentes no Spring Boot. Cada cliente pode ter sua própria agenda e seus próprios
dados. Os workers coordenam a execução pela tabela JDBC compartilhada `chronel_task`.

Este guia cobre a versão `0.1.0-SNAPSHOT`, compilada com Java 25 e Spring Boot 4.2.1.

## Experimente o Chronel

1. [Agende sua primeira fatura](getting-started.md) com um banco H2 em memória.
2. [Explore a demo](demo.md) para comparar agendadores do Spring, pausar um cliente e consultar métricas do Micrometer.

## Integre uma aplicação

- [Adicione o starter e instale a fila](installation.md) no PostgreSQL, MySQL, SQL Server ou H2.
- [Aplique migrações de banco](database-migrations.md) manualmente ou com Flyway ou Liquibase.
- [Registre handlers e agende tarefas](scheduling.md) com anotações ou beans Java.
- [Teste os exemplos de faturas](recipes.md) com envio imediato, futuro e recorrente.
- [Revise as boas práticas](best-practices.md) de transações, idempotência e retentativas.

## Implante e opere uma fila

- [Prepare a aplicação para produção](production-guide.md) com uma lista de verificação, testes de homologação e
  orientações de reversão.
- [Monitore a fila](observability.md) com Prometheus e Grafana.
- [Diagnostique uma tarefa que não executou](troubleshooting.md) usando a chave, o estado da linha e as métricas.
- [Distribua a carga entre instâncias](scalability.md) e separe produtores de workers.
- [Ajuste o desempenho](performance-tuning.md) para baixo volume, alta vazão, CPU, I/O e recorrências frequentes.
- [Compare a vazão e a latência](benchmarks.md) no SQL Server, MySQL e PostgreSQL e veja como avaliar sua carga.

## Referência e comportamento

- [Entenda a execução e o encerramento](execution.md), incluindo reservas, retentativas e recuperação.
- [Compare as estruturas de fila](databases.md), o registro indexado e as conclusões em lote.
- [Consulte as configurações e métricas](configuration.md), incluindo valores padrão e limites.
- [Revise os limites de segurança](security.md) para autorização, JSON persistido e atualizações.

## Desenvolva o Chronel

- [Gere o Javadoc e localize o código](development.md) do starter e do interpretador cron.
