# Benchmarks de vazão e latência

[Documentação](README.md) · [English](../en/benchmarks.md)

Com **75.000 ocorrências agendadas por segundo**, os três bancos confirmaram as 4,5 milhões de ocorrências previstas em
cada teste, incluindo as concluídas após o fim da medição. A vazão foi semelhante, mas o tempo de espera até o início do
handler variou. No SQL Server, 95% das tarefas confirmadas na janela começaram em até 146 ms depois do horário previsto.
No MySQL, esse tempo foi de 359 ms e, no PostgreSQL, de 561 ms.

Os resultados são de 24 de dezembro de 2026. Cada banco teve uma janela de 60 segundos nessa carga, com um handler
sintético sem chamadas externas. Use os números como referência para planejar um teste com a sua aplicação.

## Resultados com 75.000 ocorrências por segundo

| Banco                        | Confirmações em 60 s | Média por segundo | P95 até o início | P95 do início à confirmação |
|------------------------------|---------------------:|------------------:|-----------------:|----------------------------:|
| SQL Server 2025              |            4.502.323 |         75.038,72 |           146 ms |                       65 ms |
| MySQL 8.0.46 com log binário |            4.498.659 |         74.977,65 |           359 ms |                      152 ms |
| PostgreSQL 16.16             |            4.489.955 |         74.832,58 |           561 ms |                      165 ms |

Uma confirmação corresponde a uma ocorrência que o banco confirmou com sucesso. Uma transação em lote pode confirmar
várias ocorrências. O P95 até o início mede a espera desde o horário previsto até a entrada no handler. O segundo P95
mede o tempo da entrada no handler até a notificação do Spring após o commit. Para obter o P95 de ponta a ponta, meça o
intervalo completo de cada ocorrência antes de calcular o percentil.

### Por que o total difere de 4,5 milhões?

A tabela conta as confirmações observadas durante os 60 segundos. Algumas tarefas venceram no aquecimento e terminaram
durante a medição. Outras venceram na janela e terminaram depois do corte.

A auditoria conferiu separadamente cada par de cliente e horário previsto. Das 4,5 milhões de ocorrências previstas em
cada rodada, **8.488 no SQL Server, 19.076 no MySQL e 15.915 no PostgreSQL** foram confirmadas após o corte. Essas
conclusões entram na conferência de integridade e ficam fora da média por segundo. Nas três rodadas, a auditoria
encontrou zero saltos, duplicidades e pendências.

## Como o teste foi executado

- Cinco JVMs com OpenJDK 25.0.3 compartilharam uma fila e uma definição de tarefa. Cada cliente tinha uma recorrência de
  um segundo, com os horários distribuídos ao longo do segundo. O handler incrementava um contador sem fazer operações
  de entrada e saída de negócio.
- Cada JVM executou quatro instâncias de `TaskWorker` com um pool Hikari de até 18 conexões compartilhadas. O starter
  cria um worker por contexto Spring por padrão. A propriedade `chronel.workers` controla a concorrência de cada worker.
  Aumentá-la não cria os três workers adicionais usados no teste.
- As rodadas usaram threads virtuais, métricas do Chronel desativadas, `chronel.poll-interval=10ms`,
  `chronel.batch-size=512` e `chronel.batch-completions=true`. Os bancos foram testados um de cada vez em contêineres
  com limite de 5 GiB de memória.
- Cada rodada teve 8 segundos de aquecimento e 60 segundos de medição. A entrada de tarefas permaneceu aberta por mais
  500 ms. Depois, os workers terminaram as tarefas em andamento e a auditoria comparou os eventos com o estado final da
  fila.

| Banco            | `chronel.acquisition` | `chronel.workers` por worker | Condição do teste                                               |
|------------------|-----------------------|-----------------------------:|-----------------------------------------------------------------|
| SQL Server 2025  | `sqlserver-striped`   |                        1.024 | 32 faixas, nível de compatibilidade 170                         |
| MySQL 8.0.46     | `mysql-striped`       |                        1.536 | 32 faixas, `sync_binlog=1` e `innodb_flush_log_at_trx_commit=1` |
| PostgreSQL 16.16 | `registry`            |                        1.024 | Fila padrão com registro indexado                               |

Os perfis diferem na concorrência e na [estrutura da fila](databases.md). As filas striped ordenam o trabalho dentro de
cada faixa. Considere essa diferença se a aplicação exigir ordenação na fila inteira.

## O que mudou ao aumentar a carga

Um **salto** ocorre quando a recorrência avança além de um horário previsto sem confirmar a execução correspondente. A
rodada só passava se a auditoria fosse consistente, sem saltos desde o aquecimento, duplicidades, pendências,
divergências, erros ou avisos.

| Cenário                         | Resultado                                                                                                                             |
|---------------------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| MySQL com log binário, 76.000/s | Aprovado em uma rodada. As 4.560.000 ocorrências foram confirmadas, 11.884 após o corte.                                              |
| MySQL com log binário, 80.000/s | Duas rodadas com quatro workers por JVM registraram 168.574 e 386.353 saltos durante a medição.                                       |
| MySQL sem log binário, 80.000/s | Uma rodada passou com 1.024 vagas por worker. A concorrência e o log mudaram juntos, o que impede atribuir o resultado apenas ao log. |
| SQL Server, 80.000/s            | As duas rodadas confirmaram todos os horários da janela, mas reprovaram por 962 e 1.546 saltos no aquecimento.                        |

O PostgreSQL foi testado apenas a 75.000/s nesta comparação. As janelas curtas não estabelecem a capacidade sustentada
dos bancos. Uma média próxima da oferta pode esconder atrasos ou saltos.

## Como avaliar sua aplicação

1. Use um ambiente isolado com o esquema, a durabilidade, o pool de conexões e os limites de concorrência previstos para
   produção. Defina a taxa de chegada e o atraso máximo aceitável antes do teste.
2. Comece com os [valores padrão](configuration.md) e um handler representativo. Inclua a distribuição real de horários,
   o tamanho dos dados e o custo de chamadas externas, usando serviços de teste.
3. Aumente a carga em etapas. Repita cada etapa e altere um parâmetro por vez. Registre o P95 até o início, as
   confirmações por segundo e a evolução da fila vencida, inclusive durante o aquecimento.
4. Compare as ocorrências esperadas com as efetivamente confirmadas e confira as pendências depois que os workers
   terminarem. [As métricas do Chronel](configuration.md#métricas) ajudam a observar o atraso e a execução. O retorno
   bem-sucedido do handler ocorre antes do commit e, sozinho, não comprova a confirmação.
