# Diagnóstico de performance — Chronel

**Data da análise:** 27/12/2026
**Ponto de retomada:** diagnóstico concluído. A escolha dos IDs a implementar está pendente. Nenhuma refatoração foi iniciada.

## 1. Resumo Executivo

Os três principais limites estruturais identificados são:

1. **Amplificação de transações JDBC.** A confirmação individual, a renovação de posse e a recuperação competem pelas mesmas conexões. A recuperação tem custo linear de comandos SQL por tarefa expirada.
2. **Escalabilidade do polling.** Um único poller percorre sequencialmente as seleções elegíveis. O custo cresce com a quantidade de tarefas que configuram `maxConcurrency` e com a distribuição dos registros na fila.
3. **Contenção e leitura excessiva nos layouts `striped`.** Recorrências estáticas convergem para uma única faixa. Filas esparsas tornam particularmente cara a descoberta de trabalho.

O benchmark histórico do MySQL a 80 mil ocorrências/s registrou **168.574 e 386.353 horários pulados** em duas janelas de 60 segundos (`docs/pt-BR/benchmarks.md:69`).

A prioridade é reduzir o trabalho de coordenação no banco e proteger a renovação de posse. Não há evidência suficiente para justificar ajustes de GC ou flags da JVM.

**Escopo:** análise estática do checkout atual, incluindo as 73 alterações locais preexistentes, baseada no commit `780b8a5`. Nenhum arquivo foi alterado durante a auditoria.

---

## 2. Mapa de Hot Paths Identificados

Para facilitar a localização, as referências de código abaixo são relativas aos seguintes diretórios:

- **Java:** `chronel-spring-boot-starter/src/main/java/io/github/robsonkades/chronel/scheduler/`
- **SQL:** `chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/`
- **Benchmarks e documentação:** caminhos relativos à raiz do repositório.

| Fluxo | Entrypoint (arquivo:linha) | Recursos dominantes |
|---|---|---|
| Enqueue e serialização | `ChronelScheduler.java:104`, `:198` | CPU, memória, DB |
| Serialização JSON | `internal/registry/TaskRegistry.java:206` | CPU, memória |
| Polling e seleção de capacidade | `internal/worker/TaskWorker.java:399`, `:433` | DB, lock |
| Admissão por scheduler e tarefa | `internal/worker/SchedulerPool.java:188` | Lock, DB |
| Aquisição transacional | `internal/persistence/TaskStore.java:203` | DB, lock |
| Bloqueio e concessão de posse | `internal/persistence/JdbcTaskGateway.java:200` | DB, lock |
| Dispatch em Virtual Threads | `internal/worker/TaskWorker.java:496` | CPU, memória, lock |
| Dispatch para scheduler Spring | `internal/worker/ScheduledInvocation.java:103` | Fila, lock |
| Desserialização e execução | `internal/registry/TaskRegistry.java:260`, `:275` | CPU, memória, I/O |
| Confirmação individual | `internal/persistence/TaskStore.java:248` | DB, lock |
| Confirmação agrupada | `internal/worker/CompletionGroup.java:45`, `internal/persistence/TaskStore.java:132` | DB, lock, memória |
| Renovação de posse | `internal/worker/TaskWorker.java:600` | DB, lock, memória |
| Recuperação de expirados | `internal/persistence/TaskStore.java:263` | DB, lock |
| Cálculo de recorrência | `internal/Schedules.java:37`, `:65` | CPU, memória |
| Métricas globais da fila | `internal/metrics/DatabaseMetrics.java:95` | DB |

### 2.1. Modelo de execução

```text
Produtor
    └── Transação da aplicação
        ├── Serialização JSON
        ├── INSERT chronel_task
        └── afterCommit → PollSignal

TaskWorker
    ├── Platform Thread 1 → polling e aquisição
    ├── Platform Thread 2 → varredura de renovações
    ├── Platform Thread 3 → recuperação
    │
    ├── Virtual Thread por tentativa
    │   ├── Handler direto ou scheduler Spring
    │   ├── Confirmação individual ou agrupada
    │   └── Liberação de capacidade
    │
    └── Virtual Thread por renovação elegível
        └── Transação JDBC independente
```

O executor de três threads é compartilhado pelos timers. O diagrama representa suas responsabilidades lógicas, sem garantir afinidade entre tarefa e thread.

**Evidências:** `internal/worker/TaskWorker.java:71-83`, `:114-121`, `:350-367`, `:525-539`, `:600-615`.

### 2.2. Configuração efetiva do starter

| Configuração | Default | Impacto |
|---|---:|---|
| `chronel.workers` | 4 | Tentativas simultâneas por worker |
| `chronel.batch-size` | 4 | Reservas por aquisição |
| `chronel.batch-completions` | `false` | Confirmações individuais |
| `chronel.poll-interval` | 1 s | Latência de descoberta remota |
| `chronel.heartbeat-interval` | 10 s | Frequência de renovação e recuperação |
| `chronel.lease-duration` | 60 s | Janela de validade da posse |
| `chronel.retry-delay` | 30 s | Reagendamento após falha |
| `chronel.max-attempts` | 3 | Orçamento de tentativas |
| `chronel.payload.max-chars` | 1.048.576 | Limite individual do JSON |
| `chronel.metrics.database.enabled` | `false` | Contagem global desativada |

**Evidências:** `ChronelProperties.java:59-67`, `internal/registry/TaskRegistry.java:74`, `internal/metrics/MetricsProperties.java:24`.

O projeto compila para Java 25 e utiliza Spring Boot 4.2.1, conforme `pom.xml:45-47`. A JVM efetivamente implantada, o coletor, o heap, as quotas de CPU e as configurações do pool de produção são desconhecidos.

### 2.3. Fronteiras transacionais e locking

| Operação | Fronteira transacional | Comportamento |
|---|---|---|
| Enqueue | `@Transactional` — `ChronelScheduler.java:56` | Participa da transação do chamador |
| Aquisição | `REQUIRES_NEW` — `internal/persistence/TaskStore.java:37` | Bloqueia, registra posse e confirma antes do handler |
| Execução | `internal/worker/TaskWorker.java:525` | Fora da transação de aquisição |
| Confirmação | `internal/persistence/TaskStore.java:248` | Nova transação por tentativa ou grupo |
| Renovação | `internal/persistence/TaskStore.java:230` | Nova transação por posse |
| Recuperação | `internal/persistence/TaskStore.java:263` | Uma transação para toda a página |

O starter não determina explicitamente o isolamento transacional. Os benchmarks documentados utilizaram `READ COMMITTED` (`docs/pt-BR/databases.md:24`).

| Banco | Aquisição | Índice principal |
|---|---|---|
| PostgreSQL | `FOR UPDATE OF t SKIP LOCKED` — `internal/persistence/query/PostgresQueries.java:21-25` | `schema-postgresql.sql:29-33` |
| MySQL 8 | `FOR UPDATE SKIP LOCKED` — `internal/persistence/query/MySqlQueries.java:48-52` | `schema-mysql.sql:20-21` |
| SQL Server | `UPDLOCK, READPAST, READCOMMITTEDLOCK` — `internal/persistence/query/SqlServerQueries.java:34-38` | `schema-sqlserver.sql:28-31` |
| H2 | `FOR UPDATE` — `internal/persistence/query/StandardSql.java:57-63` | `schema-h2.sql:29-31` |
| MySQL striped | PK por faixa — `internal/persistence/query/MySqlQueries.java:37-43` | `schema-mysql-striped.sql:19-22` |
| SQL Server striped | `FORCESEEK` por faixa — `internal/persistence/query/SqlServerQueries.java:210-227` | `schema-sqlserver-striped.sql:29-31` |

Os schemas convencionais possuem boa correspondência entre os filtros de elegibilidade e a ordenação de aquisição. O ponto de atenção é a seletividade por nome e a recuperação de expirados.

### 2.4. Baseline disponível

Os resultados históricos de 24/12/2026 permitem identificar limites já observados.

| Banco | Oferta/s | Confirmações/s | P95 início | P99 início | Saltos na janela |
|---|---:|---:|---:|---:|---:|
| PostgreSQL | 75.000 | 74.832,58 | 561 ms | 621 ms | 0 |
| SQL Server | 75.000 | 75.038,72 | 146 ms | 274 ms | 0 |
| MySQL com binlog | 75.000 | 74.977,65 | 359 ms | 493 ms | 0 |
| MySQL com binlog | 80.000 | 77.052,05 | 737 ms | 2.737 ms | 168.574 |
| MySQL com binlog | 80.000 | 73.522,03 | 690 ms | 4.110 ms | 386.353 |

**Fonte:** `benchmarks/sqlserver/results/review/results.csv:3-8`, `docs/pt-BR/benchmarks.md:10-19`, `:39-55`.

Os ensaios usaram cinco JVMs, quatro workers por JVM, handlers sintéticos, lotes de 512 e confirmações agrupadas. Os percentis consideram as confirmações observadas dentro da janela.

Os CSVs estão presentes localmente e são ignorados pelo Git (`.gitignore:9`). Alguns registros SQL ainda referenciam o nome anterior da tabela, `fuso_task`. Portanto, constituem evidência histórica, sem comprovar o desempenho do checkout atual.

---

## 3. Achados Priorizados

A severidade considera impacto potencial, alcance e capacidade de recuperação. O P0 abaixo representa um cenário crítico de falha parcial demonstrável pelo fluxo de código. Nenhum incidente de produção foi reproduzido nesta auditoria.

### Crítico (P0)

#### [PERF-01] Falhas de renovação permitem execução concorrente da mesma ocorrência

**Skill aplicada:** distributed-systems, java-concurrency, database-performance

**Evidência:**

- `internal/worker/TaskWorker.java:606-612` — `renewing.add(claim.token())`.
- `internal/worker/TaskWorker.java:625-627` — `!store.renew(claim)` dispara `ownershipLost()`.
- `internal/worker/TaskWorker.java:636-640` — `guarded()` captura `RuntimeException` e registra o erro.
- `internal/persistence/TaskStore.java:230-237` — renovação dependente do banco.
- `internal/persistence/TaskStore.java:263-274` — recuperação de posses expiradas.
- `docs/pt-BR/execution.md:26-28` — contrato reconhece efeitos externos duplicados.

**Mecanismo de degradação:**

Uma falha de renovação por exceção não produz a mesma reação que uma renovação explicitamente recusada pelo banco.

Sequência possível:

1. Worker A inicia um handler demorado.
2. A perde acesso ao banco, mas continua acessando o serviço externo.
3. As renovações lançam exceções.
4. A posse expira após 60 segundos.
5. Worker B recupera a tarefa e posteriormente executa a tentativa seguinte.
6. A continua executando o handler original.

O token protege as alterações na fila. O efeito externo permanece sujeito à duplicidade, consumo simultâneo de recursos e novas tentativas.

O impacto é crítico para handlers financeiros, integrações externas e processamento não idempotente. O contrato atual exige idempotência do consumidor.

**Correção recomendada:**

Manter um prazo local monotônico e conservador para cada posse, atualizado somente após renovações confirmadas. Ao atingir esse prazo, interromper cooperativamente o processamento, impedir novos efeitos e preservar a contabilização da tentativa até sua saída física.

Para efeitos externos críticos, exigir identidade estável da operação e deduplicação ou fencing aplicado pelo recurso de destino.

**Como provar o ganho:**

Executar duas instâncias, bloquear exclusivamente a comunicação entre A e o banco durante uma janela superior ao lease e manter o destino externo acessível. Registrar tentativas, efeitos aceitos pelo destino, interrupções e tempo de recuperação.

O critério de segurança é impedir efeitos duplicados mesmo quando o handler original ignora a interrupção.

---

### Alto (P1)

#### [PERF-02] Confirmações individuais amplificam o custo transacional

**Skill aplicada:** database-performance, spring-boot, java-performance

**Evidência:**

- `ChronelProperties.java:66` — `@DefaultValue("false") boolean batchCompletions`.
- `internal/worker/TaskWorker.java:577-581` — escolha entre confirmação individual e agrupada.
- `internal/persistence/TaskStore.java:248-254` — `gateway.lock()`, `gateway.now()`, `finish()`.
- `internal/persistence/JdbcTaskGateway.java:393-406` — escrita individual com validação de versão.
- `benchmarks/sqlserver/results/completions/runs.csv:6-7` — comparação histórica a 1.000 tarefas/s.

**Mecanismo de degradação:**

Cada conclusão individual bem-sucedida nos bancos de servidor normalmente exige três operações SQL:

1. Bloqueio e leitura da posse.
2. Consulta ao relógio do banco.
3. Atualização ou exclusão.

Com uma aquisição PostgreSQL de quatro tarefas, o caminho convencional executa aproximadamente 16 instruções SQL, considerando quatro na aquisição e doze nas confirmações. Isso representa cinco transações, sem contabilizar heartbeats.

O benchmark histórico já demonstrou a amplificação:

| Indicador | Individual | Agrupada |
|---|---:|---:|
| Confirmações | 60.039 | 60.022 |
| Transações de conclusão | 60.039 | 13.334 |
| P95 início | 50 ms | 38 ms |
| P99 início | 84 ms | 48 ms |

A redução observada foi de **77,8% nas transações de conclusão** nessa comparação.

**Correção recomendada:**

Avaliar `chronel.batch-completions=true` para workloads de handlers curtos e idempotentes, preservando a configuração individual quando houver necessidade de isolamento entre conclusões.

PostgreSQL e SQL Server já possuem suporte. MySQL exige `mysql-striped`, conforme `internal/persistence/MySqlTaskGateway.java:237-238`.

**Como provar o ganho:**

Repetir o comparativo com os mesmos handlers, banco, durabilidade, concorrência e taxa oferecida. Medir transações por ocorrência, tempo de commit, checkout JDBC, P95/P99 e ocorrências puladas. Avaliar separadamente o risco de rollback coletivo descrito em PERF-09.

---

#### [PERF-03] Renovação simultânea cria rajadas de transações no pool JDBC

**Skill aplicada:** java-concurrency, distributed-systems, database-performance, spring-boot

**Evidência:**

- `internal/worker/TaskWorker.java:121` — `Executors.newVirtualThreadPerTaskExecutor()`.
- `internal/worker/TaskWorker.java:600-615` — uma submissão por posse elegível.
- `internal/persistence/TaskStore.java:230-237` — bloqueio, relógio e atualização.
- `internal/persistence/TaskStore.java:37` — `REQUIRES_NEW`.
- `ChronelAutoConfiguration.java:99-124` — gateway e store usam a infraestrutura JDBC da aplicação.
- `benchmarks/sqlserver/COMPARTILHADA.md:94-100` — 137 falhas de checkout, sendo 135 durante renovação.

**Mecanismo de degradação:**

O conjunto `renewing` impede renovações periódicas simultâneas do mesmo token. Entretanto, não existe um orçamento independente de concorrência para as operações JDBC de renovação.

Em um cenário com 1.024 handlers longos adquiridos próximos no tempo, uma varredura pode submeter até 1.024 renovações elegíveis, representando até 3.072 instruções SQL individuais.

As Virtual Threads aguardam conexões junto com aquisições, confirmações e recuperação.

O risco de realimentação é significativo:

```text
Aumento da espera JDBC
    → atraso nas confirmações
    → mais posses ativas
    → mais renovações
    → maior disputa por conexões
    → expirações e reexecuções
```

O ensaio histórico confirma a existência de falhas de checkout. A causa original da retenção das conexões permanece inconclusiva.

**Correção recomendada:**

Introduzir admissão limitada para renovações, compartilhada por workers que utilizam o mesmo recurso JDBC. Priorizar posses próximas da expiração e avaliar renovação agrupada com validação individual de token e validade.

O limite deve ser derivado da capacidade medida de concluir renovações dentro do lease.

**Como provar o ganho:**

Executar handlers bloqueados por múltiplos intervalos de heartbeat, variando a concorrência e mantendo o pool constante.

Medir `pending`, tempo de checkout, duração da renovação, idade do último heartbeat, expirações indevidas e tempo de recuperação após a liberação dos handlers.

---

#### [PERF-04] Recuperação de expirados executa N+1 dentro de uma única transação

**Skill aplicada:** database-performance, distributed-systems, spring-boot

**Evidência:**

- `internal/persistence/TaskStore.java:263-277` — loop sobre `gateway.expired(cutoff, properties.workers())`.
- `internal/persistence/TaskStore.java:270-273` — `gateway.lock(key)`, `gateway.now()`, `finish()`.
- `internal/persistence/query/TaskKeySql.java:139-144` — seleção ordenada por nome e ID.
- `internal/persistence/query/PostgresQueries.java:38-42` — seleção de expirados sem `SKIP LOCKED`.
- `internal/worker/TaskWorker.java:361-366` — recuperação periódica independente por worker.

**Mecanismo de degradação:**

A recuperação executa uma consulta de tempo, uma de candidatos e até três instruções adicionais por tarefa efetivamente recuperada.

| Expirados recuperados | Instruções SQL aproximadas |
|---:|---:|
| 4 | 14 |
| 128 | 386 |
| 512 | 1.538 |
| 1.024 | 3.074 |
| 1.536 | 4.610 |

O tamanho da página depende de `workers`, independentemente de `batch-size`.

Durante uma queda de instância, vários workers podem selecionar as mesmas chaves expiradas e disputar seus bloqueios. Os primeiros locks permanecem presos até o término da transação inteira.

O risco inclui contenção, crescimento do tempo de recuperação, saturação do pool e rollback de uma página extensa.

**Correção recomendada:**

Desacoplar o tamanho da página de recuperação do orçamento de execução. Processar páginas menores em transações independentes, preservando a revalidação da posse após o bloqueio e a atomicidade exigida em cada página.

Distribuir temporalmente as varreduras entre instâncias. Medir a sobreposição de candidatos antes de alterar a estratégia SQL de bloqueio.

**Como provar o ganho:**

Encerrar abruptamente uma instância com centenas de posses ativas e manter outras quatro em execução.

Comparar quantidade de instruções por recuperação, duração da transação, chaves disputadas, esperas de lock e tempo necessário para recuperar toda a fila. Verificar que cada expiração consome somente uma tentativa.

---

#### [PERF-05] `maxConcurrency` transforma o polling em uma sequência linear de transações

**Skill aplicada:** java-concurrency, database-performance, distributed-systems

**Evidência:**

- `internal/worker/SchedulerPool.java:109-116` — uma `Selection` individual para cada tarefa limitada.
- `internal/worker/SchedulerPool.java:202-215` — reserva de semáforos antes da consulta.
- `internal/worker/SchedulerPool.java:237-242` — chamada transacional a `store.acquire()`.
- `internal/worker/TaskWorker.java:433-445` — percurso sequencial de todas as seleções.
- `internal/persistence/JdbcTaskGateway.java:200-205` — `lockDue(now(), limit)`.

**Mecanismo de degradação:**

Cada nome com limite próprio recebe uma seleção independente. O poller percorre as seleções até encontrar uma página não vazia.

Com 100 tarefas limitadas, todas com capacidade disponível e somente uma com backlog, o worker pode executar 100 transações de aquisição antes de localizar trabalho.

No caminho `AUTO`, uma seleção vazia normalmente envolve a consulta ao relógio e a consulta de elegibilidade. Nesse cenário, o custo pode chegar a aproximadamente 200 instruções SQL por varredura.

O mesmo problema cresce horizontalmente com novas instâncias.

A rotação do cursor melhora a justiça entre seleções, mas mantém o custo linear.

**Correção recomendada:**

Introduzir controle individual de frequência para seleções repetidamente vazias, com espera adaptativa limitada, invalidação por submissão local e uma frequência mínima de redescoberta.

Preservar a reserva de permissões anterior à aquisição e o compartilhamento dos semáforos entre workers do mesmo contexto.

**Como provar o ganho:**

Comparar 1, 10, 100 e 1.000 nomes com `maxConcurrency`, mantendo apenas um nome com backlog.

Medir consultas vazias por confirmação, transações de aquisição por segundo, utilização efetiva dos slots e P99 por nome. Incluir inserções remotas em nomes anteriormente ociosos para detectar starvation.

---

#### [PERF-06] Todas as recorrências estáticas convergem para a mesma faixa nos layouts striped

**Skill aplicada:** distributed-systems, database-performance

**Evidência:**

- `internal/persistence/TaskStore.java:102-110` — `new TaskKey(task.name(), "recurring")`.
- `schema-mysql-striped.sql:19-22` — `CRC32(task_id) & 31`.
- `schema-sqlserver-striped.sql:21-22` — `HASHBYTES('SHA2_256', task_id) & 31`.
- `internal/persistence/query/MySqlQueries.java:65-66` — reconstrução da faixa a partir de `task_id`.
- `internal/persistence/SqlServerTaskGateway.java:157` — cálculo da faixa exclusivamente pelo ID.
- `benchmarks/sqlserver/mysql_bench.py:31-38` — benchmark distribui IDs diferentes por cliente.

**Mecanismo de degradação:**

Uma recorrência estática utiliza sempre o identificador `"recurring"`.

Como os dois schemas calculam a faixa exclusivamente pelo ID, todas as definições estáticas recebem a mesma faixa, independentemente do nome da tarefa.

Uma aplicação com 10 mil métodos `@ChronelScheduled` pode concentrar todos eles em uma das 32 faixas.

Consequências:

- Concentração dos acessos na mesma região do índice.
- Visitas improdutivas às demais faixas.
- Redução da distribuição de escritas.
- Maior competição entre workers durante vencimentos simultâneos.

O benchmark de 75 mil ocorrências/s utiliza IDs distintos e não cobre essa distribuição.

**Correção recomendada:**

Para cargas predominantemente estáticas, manter o layout convencional como referência inicial.

Caso a carga justifique `striped`, avaliar uma distribuição determinística baseada na identidade composta da tarefa, incluindo nome e ID. Essa mudança exige compatibilidade entre aplicação, dados existentes e scripts de instalação.

**Como provar o ganho:**

Comparar duas populações com a mesma cardinalidade e frequência:

- Recorrências estáticas com ID `"recurring"`.
- Recorrências programáticas com IDs distintos.

Medir ocupação por faixa, faixas visitadas por aquisição, leituras por confirmação, esperas de locks e P99 de início. Verificar a preservação da unicidade `(task_name, task_id)`.

---

#### [PERF-07] Filas esparsas tornam o polling e a recuperação striped proporcionalmente caros

**Skill aplicada:** database-performance, distributed-systems

**Evidência:**

- `internal/persistence/query/MySqlQueries.java:26-31` — `HAS_DUE`.
- `internal/persistence/query/MySqlQueries.java:37-43` — `FORCE INDEX (PRIMARY)` e ordenação por vencimento.
- `internal/persistence/MySqlTaskGateway.java:164-193` — até 32 consultas de faixa.
- `schema-mysql-striped.sql:19-22` — índices organizados por faixa e identidade.
- `internal/persistence/query/SqlServerQueries.java:210-226`, `:246-254` — varreduras de aquisição e recuperação.
- `benchmarks/sqlserver/results/review/mysql-sql.csv:7` — 114.903.109 registros examinados em 1.547 execuções de `EXISTS`.
- `benchmarks/sqlserver/results/registry/statements.csv:15` — `Clustered Index Scan` na recuperação SQL Server, com 2.316 leituras por chamada.

**Mecanismo de degradação:**

Na rodada histórica MySQL de 75 mil ocorrências/s, a verificação de existência examinou em média **74.275 registros por execução**.

O layout favorece a estabilidade da chave física durante as alterações de posse. Em contrapartida, os índices existentes não fornecem uma ordenação natural por `execution_time` dentro da faixa.

O custo cresce quando a fila acumula:

- Recorrências com vencimento distante.
- Tarefas pausadas.
- Tarefas esgotadas.
- Nomes que os workers atuais não processam.

A frequência de consultas ociosas passa a multiplicar o custo de examinar registros inelegíveis.

**Correção recomendada:**

Separar os critérios de escolha dos layouts conforme densidade de tarefas vencidas, distribuição por faixa e frequência de atualização.

Para filas grandes e esparsas, comparar diretamente o instalador convencional com o `striped`. Manter suspensa qualquer proposta de novo índice até obter planos executados e medir o custo adicional nas escritas de posse.

**Como provar o ganho:**

Executar cargas com 10 mil, 100 mil e 1 milhão de registros, variando o percentual elegível e mantendo a mesma taxa de tarefas efetivamente processadas.

Coletar:

- MySQL — `EXPLAIN ANALYZE`, `rows_examined`, tempo de ordenação e esperas InnoDB.
- SQL Server — plano real, leituras lógicas, `Sort`, `Index Scan`, esperas e spills.
- PostgreSQL — `EXPLAIN (ANALYZE, BUFFERS)` como controle do layout convencional.

Os planos com execução devem ser obtidos em ambiente isolado.

---

#### [PERF-08] Handlers bloqueados podem reter indefinidamente capacidade e posse

**Skill aplicada:** java-concurrency, distributed-systems, spring-boot

**Evidência:**

- `internal/worker/TaskWorker.java:528-533` — execução direta do handler.
- `internal/worker/ScheduledInvocation.java:123-139` — timeout de início seguido por `finished.get()` ou `finished.join()`.
- `internal/worker/TaskWorker.java:587-590` — liberação da capacidade somente no `finally`.
- `internal/worker/TaskWorker.java:600-615` — renovação enquanto a execução permanece ativa.
- `internal/worker/TaskWorker.java:747-764`, `:779-788` — `handler.join()` e espera de término sem prazo finito.

**Mecanismo de degradação:**

O timeout existente cobre a espera pelo início no scheduler externo. Depois que o handler começa, sua duração permanece sem limite imposto pelo Chronel.

Se quatro handlers bloquearem indefinidamente em I/O com a configuração padrão, todas as vagas permanecerão ocupadas.

Enquanto o banco continuar disponível, os heartbeats renovam essas posses. A recuperação por expiração não ocorrerá.

O mesmo comportamento pode impedir o encerramento ordenado da aplicação e bloquear atualizações de instâncias.

**Correção recomendada:**

Definir um orçamento opcional de execução por tarefa, separado do prazo de aquisição e do lease. Integrar esse orçamento aos timeouts dos recursos utilizados pelo handler e tornar observáveis as tentativas que ultrapassarem o prazo.

Preservar a vaga enquanto houver execução física sobrevivente. Definir uma política explícita de drenagem e escalonamento para tarefas não cooperativas.

**Como provar o ganho:**

Executar handlers com três comportamentos controlados: término normal, bloqueio interruptível e I/O que ignora interrupção.

Medir capacidade residual, idade das tentativas, renovações, progresso de tarefas independentes, tempo de shutdown e efeitos posteriores ao cancelamento.

---

### Médio (P2)

#### [PERF-09] Uma recorrência inválida pode provocar rollback coletivo de handlers bem-sucedidos

**Skill aplicada:** spring-boot, database-performance, distributed-systems

**Evidência:**

- `internal/persistence/TaskStore.java:132-161` — `completeBatch()`.
- `internal/persistence/TaskStore.java:151-153` — cálculo de `nextTime()` dentro do grupo bloqueado.
- `internal/persistence/TaskStore.java:352-355` — exceção se a agenda não avançar.
- `internal/worker/CompletionGroup.java:87-93` — falha propagada ao grupo.
- `docs/pt-BR/databases.md:145-151` — comportamento transacional documentado.

**Mecanismo de degradação:**

O cálculo da próxima execução ocorre após o bloqueio das linhas e dentro da transação coletiva.

Uma implementação personalizada de `Schedule.next()` lenta prolonga a retenção de locks. Uma exceção pode reverter todas as confirmações do grupo, inclusive de handlers que terminaram corretamente.

Em um grupo de 512 ocorrências, uma definição problemática pode provocar a recuperação e eventual reexecução de centenas de tarefas independentes.

**Correção recomendada:**

Separar a elegibilidade para confirmação agrupada de recorrências personalizadas e tarefas que exigem isolamento de falhas.

Avaliar o isolamento de erros determinísticos de agenda, preservando o rollback integral em falhas de persistência e a política atual de esgotamento.

**Como provar o ganho:**

Executar um grupo misto com uma agenda inválida, uma agenda deliberadamente lenta e tarefas válidas. Medir tempo de retenção de locks, quantidade de confirmações revertidas e reexecuções após expiração.

---

#### [PERF-10] Retries e falhas de polling podem sincronizar a frota

**Skill aplicada:** distributed-systems, java-concurrency

**Evidência:**

- `internal/worker/TaskWorker.java:408-409` — jitter aplicado ao polling ocioso.
- `internal/worker/TaskWorker.java:414-417` — falha seguida de `signal.await(Math.min(interval, 1000))`.
- `internal/persistence/TaskStore.java:290-292` — `now.plus(properties.retryDelay())`.
- `internal/worker/TaskWorker.java:572-575` — backoff após tentativa não iniciada.
- `internal/worker/SchedulerPool.java:189`, `:266-267` — `retryAt` consultado somente quando existe scheduler externo.

**Mecanismo de degradação:**

O polling saudável possui jitter. O caminho de recuperação de falhas utiliza uma espera fixa e pode ser despertado antecipadamente por `PollSignal`.

Uma indisponibilidade compartilhada do banco ou de uma dependência externa pode sincronizar as novas tentativas das instâncias.

Além disso, uma falha de validação de posse no caminho de Virtual Threads pode registrar `backoff()` sem que `Selection.acquire()` respeite esse prazo, permitindo novas aquisições imediatas.

**Correção recomendada:**

Aplicar backoff exponencial limitado com jitter às falhas transitórias de infraestrutura e respeitar o prazo de recuo também no caminho sem scheduler externo.

Manter configurável a distribuição temporal dos retries de negócio para preservar contratos que exigem atraso fixo.

**Como provar o ganho:**

Simular indisponibilidade compartilhada com cinco instâncias, restaurando a dependência simultaneamente. Comparar o pico de tentativas por intervalo, erros de checkout, tempo de recuperação e distribuição dos retries.

---

#### [PERF-11] O limite de concorrência contabiliza tarefas, mas não memória de payload

**Skill aplicada:** jvm-memory-gc, java-performance, java-concurrency

**Evidência:**

- `internal/registry/TaskRegistry.java:74` — limite padrão de 1.048.576 caracteres.
- `internal/registry/TaskRegistry.java:213-214` — `writeValueAsString(input)` antes de `checkSize(payload)`.
- `internal/persistence/JdbcTaskGateway.java:34-39` — `row.getString(3)`.
- `internal/Claim.java:18` — o record mantém o JSON completo.
- `internal/worker/TaskWorker.java:79`, `:507`, `:589` — retenção em `active` até o término da confirmação.
- `internal/registry/TaskRegistry.java:275-281` — desserialização para outro objeto.

**Mecanismo de degradação:**

A proteção individual de tamanho acontece depois da materialização completa do JSON. Na leitura, o driver também já produziu a `String` antes da validação.

A concorrência máxima limita a quantidade de tentativas, independentemente do tamanho de cada payload.

| Tentativas simultâneas | Payload médio | Volume lógico de JSON |
|---:|---:|---:|
| 4 | 1 Mi de caracteres | 4 Mi de caracteres |
| 512 | 64 Ki de caracteres | 32 Mi de caracteres |
| 1.024 | 1 Mi de caracteres | 1 Gi de caracteres |
| 6.144 | 1 Mi de caracteres | 6 Gi de caracteres |

Esses valores representam volume lógico, sem estimar o heap físico. A representação das strings, os objetos desserializados, os buffers JDBC e os objetos do handler aumentam a demanda real.

Quando o banco demora para confirmar, o JSON permanece alcançável por mais tempo. Isso pode aumentar sobrevivência e promoção de objetos.

**Correção recomendada:**

Estabelecer um orçamento de memória por população de tarefas, relacionando a distribuição real de payloads com a concorrência admitida. Avaliar admissão ponderada por tamanho e serialização com limite aplicado durante a escrita.

Preservar as verificações de segurança atuais do Jackson.

**Como provar o ganho:**

Capturar JFR em carga representativa com payloads pequenos, médios e próximos do limite. Medir bytes alocados por confirmação, alocação por segundo, ocupação após GC, promoção, RSS e P99.

Comparar também cenários de confirmação rápida e JDBC congestionado. Sem esses dados, a atribuição de custo ao GC permanece inconclusiva.

---

#### [PERF-12] O hash do payload participa da seção sincronizada de dispatch

**Skill aplicada:** java-performance, jvm-execution, jvm-platform, java-concurrency

**Evidência:**

- `internal/Claim.java:18` — record com `String payload`, sem implementação própria de `hashCode()`.
- `internal/worker/TaskWorker.java:79` — `ConcurrentHashMap<Claim, Execution>`.
- `internal/worker/TaskWorker.java:496-509` — `synchronized startClaim()` executa `active.put(claim, execution)`.
- `internal/worker/TaskWorker.java:600-615` — renovação utiliza o mesmo monitor do worker.

A implementação local de referência do Temurin 25.0.3, consultada em `lib/src.zip`, confirma o cálculo de hash pelos componentes do record em `java.base/java/lang/runtime/ObjectMethods.java:215-225` e o acesso ao hash da chave em `java.base/java/util/concurrent/ConcurrentHashMap.java:1022-1024`.

**Mecanismo de degradação:**

O primeiro cálculo de hash para uma `String` recém-materializada pode exigir a leitura do conteúdo inteiro.

Como o payload faz parte do record utilizado como chave, esse trabalho pode ocorrer dentro do monitor compartilhado entre admissão e varredura de renovação.

O custo potencial cresce com o tamanho do JSON. O hash de `String` pode ser reutilizado posteriormente, portanto a hipótese principal é o primeiro cálculo durante a inserção.

**Correção recomendada:**

Avaliar a indexação das execuções ativas exclusivamente pelo token UUID da tentativa, mantendo o `Claim` como estado associado.

Preservar a identidade da execução e a proteção contra renovações atrasadas de tentativas anteriores.

**Como provar o ganho:**

Comparar o dispatch com payloads de 1 KiB, 64 KiB e 1 MiB. Utilizar JFR de CPU e `JavaMonitorEnter`, verificando as pilhas de `Claim.hashCode`, `String.hashCode`, `ConcurrentHashMap.putVal` e `TaskWorker.startClaim`.

A mudança só se justifica se o custo por confirmação ou a espera pelo monitor forem materiais.

---

#### [PERF-13] SQL Server gera tokens especulativos mesmo em aquisições vazias

**Skill aplicada:** java-performance, jvm-memory-gc, database-performance

**Evidência:**

- `internal/persistence/SqlServerTaskGateway.java:195-213` — criação de `UUID[size]`, `StringBuilder(36 * size)` e geração antecipada de tokens.
- `internal/persistence/SqlServerTaskGateway.java:228-252` — criação de `Claim[]` e cópia da lista de resultados.
- `internal/persistence/SqlServerTaskGateway.java:49` — `MAX_GRANT = 512`.

**Mecanismo de degradação:**

Nos modos SQL Server que utilizam o grant combinado, a aplicação gera a quantidade máxima solicitada de tokens antes de conhecer a quantidade de linhas elegíveis.

Uma aquisição vazia com limite de 512 produz até 512 UUIDs e uma representação de 18.432 caracteres para os tokens, além dos arrays auxiliares.

Com polling frequente e muitas seleções ociosas, esse custo existe mesmo sem confirmação de tarefas.

O problema não se aplica ao caminho `AUTO` que gera os tokens durante a leitura das linhas encontradas.

**Correção recomendada:**

Medir o desperdício de tokens por aquisição. Caso seja material, avaliar um limite especulativo adaptativo para seleções ociosas, recuperando a capacidade total quando houver backlog.

Preservar a geração de um token novo por tentativa e a aquisição combinada em uma única chamada JDBC.

**Como provar o ganho:**

Executar filas vazias, esparsas e permanentemente ocupadas. Medir UUIDs gerados por reserva efetiva, CPU, bytes alocados por polling, volume transmitido ao banco e latência da primeira tarefa após ociosidade.

---

#### [PERF-14] Métricas globais podem multiplicar leituras integrais da fila

**Skill aplicada:** database-performance, spring-boot, distributed-systems

**Evidência:**

- `internal/metrics/ChronelMetricsAutoConfiguration.java:53-60` — ativação por `chronel.metrics.database.enabled=true`.
- `internal/metrics/MetricsProperties.java:24-31` — intervalo padrão de 30 segundos, aceitando valores a partir de 1 ms.
- `internal/metrics/DatabaseMetrics.java:74-98` — sampler independente por contexto Spring.
- `internal/persistence/query/StandardSql.java:14-19` — três agregações `SUM(CASE...)` sobre `chronel_task`, sem `WHERE`.
- `internal/persistence/query/TaskKeySql.java:89` — tarefas esgotadas permanecem pausadas.

**Mecanismo de degradação:**

Cada instância com a funcionalidade habilitada recalcula os totais globais da mesma fila.

Em um cenário com cinco instâncias e um milhão de registros, uma rodada completa de atualização representa cinco milhões de registros logicamente considerados pelas agregações.

Tarefas avulsas bem-sucedidas são removidas e recorrências reutilizam suas linhas. O crescimento relevante ocorre com tarefas futuras, pausadas, esgotadas ou abandonadas por definições removidas.

**Correção recomendada:**

Manter a coleta global desativada nos workers quando outro componente já realiza a mesma agregação. Concentrar a amostragem em uma instância designada e estabelecer uma política operacional de revisão das tarefas permanentemente pausadas.

**Como provar o ganho:**

Comparar uma e cinco instâncias com o sampler habilitado. Medir leituras lógicas, consumo de CPU do banco, tempo da agregação, espera de conexões e impacto sobre a aquisição.

---

### Componentes adequadamente projetados

| Componente | Avaliação | Evidência |
|---|---|---|
| Separação entre aquisição e handler | Evita manter a transação de reserva durante o processamento de negócio | `internal/worker/TaskWorker.java:439-441`, `:525-539` |
| Backpressure de execução | Aquisição limitada pela capacidade disponível | `internal/worker/TaskWorker.java:403-405` |
| Limite por tarefa | Permissões obtidas antes da aquisição e devolvidas em páginas parciais | `internal/worker/SchedulerPool.java:202-224` |
| Cache de recorrências | Capacidade limitada a 1.024 entradas | `internal/persistence/TaskStore.java:58` |
| Sinalização local | Fila de capacidade 1 evita acúmulo de notificações | `internal/worker/PollSignal.java:16`, `:41-52` |
| Relógio dos leases | Obtém horário do banco após o bloqueio | `internal/persistence/JdbcTaskGateway.java:200-204` |
| Validação de posse | Token, heartbeat e versão protegem alterações obsoletas | `internal/persistence/TaskStore.java:230-254` |
| Cálculo de taxa fixa | Avanço aritmético evita percorrer todos os períodos perdidos | `internal/Schedules.java:65-71` |
| Contagem de filas | Desativada por padrão | `internal/metrics/MetricsProperties.java:24` |

### Hipóteses descartadas ou inconclusivas

- **Pinning de Virtual Threads:** não há evidência de pinning material. O projeto utiliza Java 25 e o acesso JDBC da validação ocorre fora do monitor de handoff (`internal/worker/ScheduledInvocation.java:184-197`).
- **Vazamento de memória:** não encontrei cache estático de crescimento irrestrito no caminho principal. A retenção identificada em PERF-11 depende da população ativa e de sua duração.
- **Reflexão e JIT:** existe invocação reflexiva por execução em `internal/registry/AnnotatedTasks.java:150`, `:160`. O método é resolvido durante a descoberta. Sem perfil de CPU e registros de compilação, não há justificativa para substituir o mecanismo por `MethodHandle`.
- **Streams e coleções:** a ordenação em `internal/persistence/MySqlTaskGateway.java:244-247` e `internal/persistence/SqlServerTaskGateway.java:307-310` participa do protocolo de aquisição ordenada de locks. Sua remoção exige evidência de custo e validação de concorrência.
- **N+1 de Hibernate:** a persistência principal utiliza JDBC explícito. A amplificação relevante está em PERF-04.
- **Deadlocks e lock escalation:** existem cenários de contenção, mas faltam grafos de deadlock ou planos atuais que comprovem esses fenômenos no checkout analisado.
- **Paginação profunda:** não foi identificado `OFFSET` crescente no hot path de aquisição.

---

## 4. Plano de Execução Sugerido

### Etapa 1 — Quick wins e estabelecimento da referência

| Ordem | ID | Ação | Impacto esperado | Esforço |
|---:|---|---|---|---|
| 1 | PERF-02 | Comparar confirmação individual e agrupada | Alto | Baixo |
| 2 | PERF-14 | Eliminar amostragem global redundante, quando habilitada | Médio | Baixo |
| 3 | PERF-10 | Corrigir recuo após falhas e distribuir retries | Alto em incidentes | Baixo |
| 4 | PERF-12 | Medir hash do payload durante dispatch | Dependente do payload | Baixo |
| 5 | PERF-13 | Medir geração especulativa de tokens SQL Server | Dependente da ociosidade | Baixo |

### Etapa 2 — Segurança operacional e controle de concorrência

| Ordem | ID | Ação | Impacto esperado | Esforço |
|---:|---|---|---|---|
| 6 | PERF-01 | Proteger execução durante perda prolongada de autoridade | Crítico | Alto |
| 7 | PERF-03 | Controlar concorrência das renovações JDBC | Muito alto | Médio/alto |
| 8 | PERF-04 | Limitar transações de recuperação | Muito alto | Médio |
| 9 | PERF-08 | Introduzir orçamento de execução e drenagem | Alto | Alto |
| 10 | PERF-09 | Isolar falhas determinísticas em confirmações agrupadas | Alto em falhas | Médio |

**PERF-01 deve ser tratado imediatamente caso existam handlers com efeitos externos não idempotentes.** Nesse cenário, sua correção precede os experimentos de aumento de throughput.

### Etapa 3 — Escalabilidade estrutural

| Ordem | ID | Ação | Impacto esperado | Esforço |
|---:|---|---|---|---|
| 11 | PERF-05 | Reduzir polling linear entre seleções | Alto | Médio/alto |
| 12 | PERF-11 | Controlar o volume de payload em memória | Alto para payloads grandes | Médio/alto |
| 13 | PERF-06 | Corrigir distribuição de recorrências estáticas | Alto para filas striped | Alto |
| 14 | PERF-07 | Validar custo físico dos layouts por densidade | Alto | Alto |

### Protocolo obrigatório de validação

Antes e depois de cada intervenção, executar uma matriz controlada:

| Dimensão | Cenários propostos |
|---|---|
| Instâncias | 1, 2 e 5 JVMs |
| Distribuição | Um nome, múltiplos nomes e múltiplos limites individuais |
| Handler | CPU curta, I/O curto, duração superior ao heartbeat |
| Payload | 1 KiB, 64 KiB e próximo ao limite |
| Fila | Vazia, esparsa, backlog contínuo e expirados em massa |
| Falhas | Banco lento, perda parcial de conectividade e encerramento abrupto |
| Persistência | Configuração convencional e modos opcionais compatíveis |

**Métricas de decisão:**

- Confirmações efetivamente persistidas por segundo.
- P50, P95 e P99 entre vencimento, início e commit.
- Consultas e transações por confirmação.
- Espera, ocupação e tempo de retenção das conexões.
- Leituras lógicas e registros examinados por aquisição.
- Atraso das renovações e expirações indevidas.
- CPU e bytes alocados por confirmação.
- Ocupação após GC, pausas e RSS.
- Duplicidades, saltos, falhas e tempo de drenagem.

Os experimentos devem preservar durabilidade, distribuição de dados e taxa oferecida. Cada alteração deve ser isolada e revertida quando degradar a integridade das ocorrências ou ultrapassar os limites de latência e recursos definidos para o workload.

### Veredito técnico

O maior potencial imediato está em **reduzir a quantidade de trabalho transacional por ocorrência e evitar que a manutenção dos leases concorra indiscriminadamente com a execução útil**.

A arquitetura já possui mecanismos importantes de admissão, batching, recuperação e proteção de posse. Os limites mais relevantes aparecem na interação entre esses mecanismos quando cresce a concorrência ou ocorre uma falha parcial.

A análise foi exclusivamente de leitura. Não executei builds, benchmarks, profiling, alterações de schema ou refatorações. Os ganhos propostos permanecem pendentes de validação no artefato atual.

---

### Decisão pendente para a retomada

**Quais IDs você quer que eu implemente primeiro?**

Minha recomendação inicial é **PERF-02, PERF-03, PERF-04 e PERF-10**, com PERF-01 prioritário para operações externas não idempotentes.

Aguardo sua definição antes de alterar qualquer código.
