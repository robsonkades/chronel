# Execução e encerramento de tarefas

[Documentação](README.md) · [English](../en/execution.md)

## Contrato de execução

- O starter usa [uuidv7](https://github.com/robsonkades/uuidv7) 1.3.0 para IDs automáticos de tarefas e workers e para
  um novo token de posse a cada tentativa.
  Preserva IDs explícitos e o ID fixo `recurring`. Colunas UUID existentes e tokens em uso continuam válidos.
- A transação de quem envia a tarefa confirma ou desfaz o envio. Uma chave primária repetida pode causar violação de
  restrição e reverter a transação.
  Uma tarefa avulsa concluída com sucesso libera a chave. Não há registro permanente de deduplicação.
- Cada instância tem um processo de consulta que reserva tarefas até o limite de vagas e do lote. Cada reserva recebe um
  token novo.
  A transação é confirmada antes de chamar o handler
  no [agendador escolhido](scheduling.md#escolha-um-agendador-do-spring).
  A consulta pode pular linhas bloqueadas, então a execução concorrente não garante FIFO estrito.
  Os bancos de servidor fornecem o relógio para calcular a validade da reserva. O H2 embarcado compartilha o relógio da
  JVM.
- Se já passou meio intervalo de heartbeat desde o início da aquisição, o worker verifica e renova a posse antes de
  iniciar o handler, inclusive no agendador da aplicação.
  Se não confirmar a posse, deixa de invocar o handler. O encaminhamento rápido dispensa uma consulta extra ao banco.
- Envios e retomadas locais sinalizam o worker após o commit. Ao terminar, o handler libera a vaga e desperta o worker.
  A busca periódica cobre outros nós e horários futuros. Sinais simultâneos compartilham uma notificação pendente. A
  espera ociosa tem variação de até 10%.
- Renovações e conclusões exigem um token válido. A recuperação desconta uma tentativa vencida do limite de tentativas.
  O responsável anterior pode já ter produzido efeitos externos. **Torne os handlers idempotentes.** A interrupção é
  cooperativa. O prazo local usa o relógio monotônico e conta desde o início da aquisição ou da última
  renovação confirmada. Uma exceção ou uma chamada JDBC bloqueada não estende o prazo. Ao vencê-lo, o worker
  solicita interrupção, deixa de renovar e não confirma o resultado. A vaga permanece ocupada até o retorno.
  Use um identificador estável da operação para deduplicar efeitos no destino. O token muda a cada tentativa.
- Seleções ociosas com `maxConcurrency` espaçam consultas até `chronel.poll-interval`. Um envio ou uma
  retomada local invalida a espera do nome após o commit. Falhas de consulta causam recuo exponencial com
  variação aleatória de até 30 s. Apenas o encerramento antecipa essa espera.
- Retentativas preservam o payload e o horário nominal. Ao esgotar o limite, uma tarefa avulsa fica pausada até a
  retomada explícita.
  A recorrente avança para a próxima ocorrência e reinicia a contagem. Se a recuperação esgotar o limite e não conseguir
  calcular o próximo horário,
  registra o nome da definição e pausa a tarefa para permitir a recuperação das demais. Corrija a agenda antes de
  retomar.
- Cada recorrência reutiliza uma linha. Cron e taxa fixa pulam horários passados. O atraso fixo começa na conclusão.
  Agendas por intervalo executam pela primeira vez um intervalo após o registro. A inicialização preserva as linhas
  existentes.
  Mudanças em uma agenda estática valem no próximo reagendamento. Recorrências tipadas usam a agenda persistida no
  envio.
- O starter não mantém histórico de execução, cadastro persistente de nós, limite global de taxa, painel ou migração
  automática de esquema.
  Nomes sem definição permanecem na tabela até que um worker tenha a definição correspondente.

## Encerramento ordenado

Quando o Spring fecha o contexto, inclusive no encerramento normal da JVM por `SIGTERM`, o worker para de consultar a
fila e iniciar tarefas.
Reservas obtidas durante o encerramento e chamadas que aguardam no agendador da aplicação são liberadas sem consumir uma
tentativa.
As tarefas continuam disponíveis para outras instâncias ou após a reinicialização.

Handlers ativos mantêm as reservas até terminar. O worker aguarda as transações de conclusão, inclusive commits em grupo
e tratamento de falhas,
antes de encerrar seus próprios executores. A perda de uma reserva ainda pode interromper o handler.
O agendador fornecido pela aplicação continua sob controle dela.

Para encerrar o Spring de dentro de um handler, injete `io.github.robsonkades.chronel.scheduler.ChronelShutdown`, chame
`shutdown.request()` e retorne.
O bean está disponível com o worker habilitado. A primeira chamada bloqueia novas admissões e inicia outra thread para
fechar o contexto.
Chamadas repetidas são seguras. Não espere pelo encerramento dentro do handler.

Chamar `context.close()` diretamente no handler pode destruir a fonte de dados antes do retorno.
O Chronel registra o uso incorreto e deixa a reserva expirar. A recuperação pode executar a tarefa novamente.

O Chronel não impõe prazo fixo para aguardar o fim das tarefas. Configure limites de tempo para operações de entrada e
saída.
Dê à plataforma tempo para a tarefa mais longa e seu commit. Uma interrupção forçada pula o encerramento ordenado.
Reservas pendentes seguem a política normal de expiração e recuperação.

Consulte a [configuração do worker](configuration.md) e
as [conclusões em lote](databases.md#conclusões-em-lote-no-postgresql-sql-server-e-mysql).
