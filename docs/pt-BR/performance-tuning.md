# Ajuste o desempenho para sua carga

[Documentação](README.md) · [English](../en/performance-tuning.md)

Comece pelos [valores padrão](configuration.md) e registre taxa de chegada, confirmações por segundo, P95 até o início,
duração do handler, tarefas vencidas e espera por conexão. Use os mesmos dados, padrão de chegada, estrutura de fila e
ajustes de durabilidade em cada comparação.

## Escolha um experimento

Use os valores como pontos de partida para testes controlados. Mantenha a menor mudança que atenda à meta de atraso sem
aumentar erros ou pendências.

| Carga                         | Primeiro experimento                                                                                              | Quando parar de aumentar a concorrência                                            |
|-------------------------------|-------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------|
| Baixo volume                  | Mantenha 4 vagas, lote de 4 e intervalo de 1 s. Meça um envio por outro nó.                                       | O atraso já atende à meta. Consultas mais frequentes aumentam as leituras ociosas. |
| Espera por I/O externo        | Teste 4 e depois 8 vagas com tempo limite nas chamadas HTTP.                                                      | Aumentam as recusas do serviço externo, as falhas ou as esperas.                   |
| Uso intenso de CPU            | Limite um pool dedicado do Spring à capacidade de CPU disponível para handlers. Ajuste as vagas a esse orçamento. | A CPU satura ou o P95 sobe sem ganho de vazão.                                     |
| Alto volume e handlers curtos | Com 8 vagas livres, compare lotes de 4 e 8. Teste o agrupamento de conclusões separadamente.                      | Aumentam as esperas por bloqueio, o tempo de confirmação ou as recuperações.       |
| Recorrências frequentes       | Meça saltos e P95 além da vazão. Compare estruturas em bancos de teste separados.                                 | Aparecem saltos ou a ordem deixa de atender ao requisito.                          |
| Várias instâncias             | Comece dividindo o mesmo total de vagas entre duas JVMs.                                                          | Novos nós aumentam a contenção sem reduzir tarefas vencidas.                       |

Por exemplo, 40 chamadas/s com duração média de 200 ms no handler ocupam cerca de 8 vagas em média. Essa estimativa
exclui picos, encaminhamento e confirmação. Teste a folga necessária diante dos limites reais. Com um worker por
instância, o exemplo abaixo testa oito vagas e uma espera ociosa menor. Altere uma propriedade por rodada para
identificar o efeito.

```properties
chronel.workers=8
chronel.batch-size=4
chronel.poll-interval=250ms
chronel.batch-completions=false
```

## Confira os limites reais

- **Agendador.** Um `ThreadPoolTaskScheduler` de duas threads pode limitar esse pool a duas reservas ativas mesmo com
  oito vagas. Lotes maiores que a capacidade livre não criam vagas. Confira
  a [seleção do agendador](scheduling.md#escolha-um-agendador-do-spring).
- **HikariCP.** Conte os usos simultâneos de conexões, incluindo requisições da aplicação, handlers com transações JDBC
  abertas, aquisição, renovação e conclusão. Uma vaga não ocupa uma conexão continuamente. Se três réplicas usarem
  `spring.datasource.hikari.maximum-pool-size=12` cada, considere até 36 conexões desses pools, além de outros clientes
  e da sobreposição entre versões na implantação. Meça a espera por conexão antes de mudar o limite.
- **Consultas.** Envios locais sinalizam o worker após o commit. Consultar mais cedo ajuda principalmente nos envios
  remotos e nos horários futuros. Compare o volume de consultas ociosas antes de reduzir o intervalo.
- **Recuperação.** Mantenha a validade da reserva em pelo menos dois intervalos de heartbeat. Verifique a latência de
  renovação durante pausas da JVM e contenção no banco. Reservas mais curtas podem aumentar reexecuções.

## Compare as opções de banco

PostgreSQL e SQL Server aceitam conclusões em lote. No MySQL, o agrupamento exige `mysql-striped`. O H2 conclui
individualmente. Teste `chronel.batch-completions=true` apenas com handlers idempotentes que tolerem rollback
compartilhado. A formação do grupo pode esperar até 2 ms.

No SQL Server, compare `auto` e `sqlserver-output` na fila padrão antes de testar striped. No MySQL, preserve as
condições reais de log binário e durabilidade. No PostgreSQL, compare `auto` e `registry` quando os workers atenderem
conjuntos diferentes de tarefas. Consulte os [pré-requisitos por banco](databases.md).

Repita o melhor cenário sob carga prolongada e durante a reinicialização de um worker. Reverta a última mudança se as
conclusões caírem ou os atrasos aumentarem. Use os [benchmarks](benchmarks.md) como referência e
o [monitoramento](observability.md) para acompanhar regressões.
