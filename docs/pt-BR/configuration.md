# Configuração

[Documentação](README.md) · [English](../en/configuration.md)

| Propriedade                                 | Padrão    | Efeito                                                                                                                       |
|---------------------------------------------|-----------|------------------------------------------------------------------------------------------------------------------------------|
| `chronel.enabled`                           | `true`    | Ativa o starter                                                                                                              |
| `chronel.worker-enabled`                    | `true`    | Inicia o worker e registra recorrências. Desative para um produtor sem worker                                                |
| `chronel.startup-delay`                     | `0s`      | Espera antes das consultas e da recuperação. Aceita durações não negativas, como `500ms` ou `10s`                            |
| `chronel.workers`                           | `4`       | Limite de reservas por worker                                                                                                |
| `chronel.payload.max-chars`                 | `1048576` | Limite positivo em unidades UTF-16 do JSON serializado, verificado na escrita e na leitura                                   |
| `chronel.batch-size`                        | `4`       | Máximo de reservas por transação de aquisição                                                                                |
| `chronel.batch-completions`                 | `false`   | Agrupa confirmações de sucesso no PostgreSQL, no SQL Server e em `mysql-striped`                                             |
| `chronel.acquisition`                       | `auto`    | Padrão do banco, `registry` nos quatro bancos, `postgresql-join`, `sqlserver-output`, `sqlserver-striped` ou `mysql-striped` |
| `chronel.poll-interval`                     | `1s`      | Espera ociosa entre consultas, sujeita a variação                                                                            |
| `chronel.heartbeat-interval`                | `10s`     | Intervalo de renovação e recuperação                                                                                         |
| `chronel.lease-duration`                    | `60s`     | Validade da reserva, no mínimo dois intervalos de heartbeat                                                                  |
| `chronel.max-attempts`                      | `3`       | Total de tentativas, incluindo a primeira                                                                                    |
| `chronel.retry-delay`                       | `30s`     | Espera fixa após falha ou expiração                                                                                          |
| `chronel.metrics.enabled`                   | `true`    | Ativa a instrumentação quando há registro do Micrometer                                                                      |
| `chronel.metrics.database.enabled`          | `false`   | Coleta contagens da tabela inteira em segundo plano                                                                          |
| `chronel.metrics.database.refresh-interval` | `30s`     | Espera entre coletas, mínimo de `1ms`                                                                                        |

`chronel.workers`, `chronel.max-attempts` e `chronel.batch-size` devem ser positivos.
`chronel.poll-interval`, `chronel.heartbeat-interval` e `chronel.retry-delay` devem ser de pelo menos `1ms`.
Consulte os [modos de aquisição e conclusões em lote](databases.md).

O atraso inicial começa após o registro das recorrências de cada worker.
A aplicação pode enviar tarefas durante a espera. Os envios preservam os horários originais e não antecipam o início do
worker.
Cada instância tem seu próprio temporizador.

Mantenha os mesmos ajustes de validade e retentativas em todos os nós.
Antes de ir para produção, valide a contenção, a precisão dos horários e a recuperação no banco de destino. Simule
falhas reais do processo sob carga.

## Métricas

Consulte [Prometheus e Grafana](observability.md) para ver consultas e alertas. Use
o [guia de desempenho](performance-tuning.md) para testar mudanças de concorrência e tamanho de lote.

O Micrometer é opcional. Forneça um `MeterRegistry` único ou primário para coletar métricas.
A [demo](demo.md#métricas) inclui o Actuator e o registro do Prometheus. A aplicação escolhe quais endpoints expor.

| Métrica                        | Tipo    | O que mede                                                                                                  |
|--------------------------------|---------|-------------------------------------------------------------------------------------------------------------|
| `chronel.tasks.execution`      | Timer   | Tentativas e duração desde a decodificação até o retorno do handler, por `outcome` (`success` ou `failure`) |
| `chronel.tasks.active`         | Gauge   | Tentativas ativas por definição de tarefa                                                                   |
| `chronel.tasks.delay`          | Timer   | Tempo do horário previsto da tentativa até seu início, incluindo a espera no pool                           |
| `chronel.tasks.retries`        | Counter | Tentativas iniciadas após falha anterior                                                                    |
| `chronel.tasks.rejected`       | Counter | Envios rejeitados pelo agendador antes do início do handler                                                 |
| `chronel.tasks.recovered`      | Counter | Reservas vencidas recuperadas por este worker, contabilizadas após o commit                                 |
| `chronel.pool.active`          | Gauge   | Handlers do Chronel ativos no agendador                                                                     |
| `chronel.pool.capacity`        | Gauge   | Tamanho básico do pool quando disponível. Caso contrário, `chronel.workers`                                 |
| `chronel.pool.available`       | Gauge   | Capacidade menos os handlers do Chronel em execução, com mínimo zero                                        |
| `chronel.acquisition.duration` | Timer   | Tempo de aquisição por pool, incluindo consultas vazias e falhas                                            |
| `chronel.tasks.pending`        | Gauge   | Linhas sem pausa ou reserva, inclusive tarefas futuras                                                      |
| `chronel.tasks.overdue`        | Gauge   | Pendências com horário igual ou anterior ao relógio do banco                                                |
| `chronel.tasks.paused`         | Gauge   | Todas as linhas pausadas                                                                                    |

As métricas de tarefa aparecem no primeiro uso. A tag `task` identifica a definição registrada.
A tag `scheduler` identifica o bean selecionado ou `virtual` quando o Chronel usa uma thread virtual própria.
Apelidos do mesmo bean compartilham o pool. As tags excluem IDs de clientes, chaves de instâncias e payloads.
A recuperação é contada por instância. O handler pode terminar com sucesso mesmo que a confirmação no banco falhe
depois.
Sincronize os relógios da aplicação e do banco para medir atrasos. Atrasos negativos são registrados como zero.

A disponibilidade do pool é uma estimativa. Executores compartilhados podem atender outros trabalhos.
`chronel.workers` limita as reservas simultâneas de todos os pools de cada worker.
A consulta de aquisição lê o horário da tarefa e a contagem de falhas a cada reserva.

Os três últimos indicadores exigem `chronel.metrics.database.enabled=true`.
Cada coletor lê periodicamente a hora do banco e agrega toda a tabela `chronel_task`.
As consultas de métricas usam valores em cache. Uma amostra indisponível retorna `NaN`.
Em bancos compartilhados, habilite a coleta em apenas uma instância para evitar leituras e contagens duplicadas.
Uma instância que atua apenas como produtora também pode coletar esses indicadores.
