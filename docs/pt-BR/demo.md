# Chronel Demo

[Documentação](README.md) · [English](../en/demo.md)

Execute na raiz do repositório com JDK 25 e PowerShell. Estes exemplos usam a porta 8080.
Se estiver ocupada, acrescente `--server.port=18080` a cada comando Java e ajuste as URLs.

```powershell
.\mvnw.cmd verify
$jar = '.\chronel-demo\target\chronel-demo-0.1.0-SNAPSHOT.jar'
java -jar $jar
```

O perfil padrão é `pools`. Procure `thread=DEFAULT-` e `thread=SCHED-` no log.
Por padrão, a demo grava os agendamentos no H2 em memória. Ao encerrar com Ctrl+C, os dados
são descartados. Pare a aplicação antes de iniciar outro perfil na mesma porta.

## SQL Server local

Pare a demo e crie um banco exclusivo na instância local com `CREATE DATABASE chronel_demo;`.
O usuário precisa de permissão para criar tabelas e índices, consultar e alterar os dados.
Use o JAR gerado acima e informe a senha no PowerShell 7.

```powershell
$env:SQLSERVER_PASSWORD = Read-Host 'Senha do SQL Server' -MaskInput
java -jar $jar --spring.profiles.active=sqlserver
```

O [perfil](../../chronel-demo/src/main/resources/application-sqlserver.properties) usa `localhost:1433`, o banco
`chronel_demo` e o usuário `sa`. Para alterar esses valores, defina `SQLSERVER_PORT`, `SQLSERVER_DATABASE` e
`SQLSERVER_USERNAME`. A conexão confia no certificado do servidor local. A aplicação aceita requisições HTTP
em `127.0.0.1` e desativa o console do H2.

O perfil `sqlserver` ativa `pools` e cria a fila e as [tabelas de exemplo](../../chronel-demo/src/main/resources/demo-sqlserver.sql)
na primeira execução. Use as mesmas [requisições HTTP](../../chronel-demo/examples.http).
Pagamentos, reservas e chaves dos agendamentos persistem após reiniciar. Para repetir os exemplos do início,
aponte `SQLSERVER_DATABASE` para um novo banco vazio.

## Escolha uma funcionalidade do Chronel

Clique no pacote para abrir o código. O perfil padrão é `pools`. Pare a aplicação antes de trocar de perfil. Para testar
a prioridade, por exemplo, execute `java -jar $jar --spring.profiles.active=priority`.

| Pacote                                                                                                                                | API                               | Perfil     | Exemplo                                                                                          |
|---------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------|------------|--------------------------------------------------------------------------------------------------|
| [enqueue](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/enqueue/InvoiceDelivery.java)                  | `enqueue` + `@ChronelTask`        | `pools`    | Envie a fatura 1001 e acompanhe a entrega pela `TaskKey`. Uma fatura inexistente desfaz o envio. |
| [schedule](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/SeatReservations.java)               | `schedule(input, id, when)`       | `pools`    | Libere um assento sem confirmação após 30 segundos. A reserva e a tarefa usam a mesma transação. |
| [recurring](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)           | `scheduleRecurring`               | `pools`    | Calcule saldos com taxa fixa, atraso fixo e cron com fuso horário.                               |
| [pauseresume](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/pauseresume/ScheduleControls.java)         | `pause` / `resume`                | `pools`    | Pause e retome um único extrato sem interromper os demais.                                       |
| [cron](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/cron/InvoiceReconciliation.java)                  | `@ChronelScheduled(cron)`         | `pools`    | Compare os valores faturados e recebidos a cada segundo.                                         |
| [fixedrate](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/fixedrate/ExportIndex.java)                  | `@ChronelScheduled(fixedRate)`    | `pools`    | Publique a lista de exportações disponíveis a cada dez segundos.                                 |
| [fixeddelay](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/fixeddelay/MailboxCleanup.java)             | `@ChronelScheduled(fixedDelay)`   | `pools`    | Remova entregas com mais de um dia e aguarde um minuto após cada execução.                       |
| [schedulers](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/QuarterlyExports.java)           | `scheduler`                       | `pools`    | Execute as exportações CSV no pool qualificado como `finance`.                                   |
| [taskbeans](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/taskbeans/AccountTasks.java)                 | `Task.OneTime` / `Task.Recurring` | `beans`    | Escolha dois beans para o mesmo tipo de entrada e registre um resumo recorrente.                 |
| [priority](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/priority/ShipmentPriority.java)               | `schedule(..., priority)`         | `priority` | Despache a entrega expressa primeiro quando os horários coincidem.                               |
| [retry](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/retry/PaymentReceipt.java)                       | `max-attempts` / `retry-delay`    | `retry`    | Observe as tentativas e retome a emissão do recibo após o pagamento.                             |
| [rejection](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/rejection/RejectOnceScheduler.java)          | `RejectedExecutionException`      | `reject`   | Recuse um envio antes da execução e libere a reserva sem consumir uma tentativa.                 |
| [customschedule](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/customschedule/SettlementSchedule.java) | `Schedule.next`                   | `custom`   | Agende a liquidação às 9h em São Paulo, pulando fins de semana e feriados configurados.          |
| [shutdown](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/shutdown/EndOfDay.java)                       | `ChronelShutdown.request()`       | `shutdown` | Some os pagamentos e encerre a aplicação a partir de uma tarefa.                                 |

O perfil `priority` usa um worker para mostrar a entrega expressa antes da normal. Com vários workers, a ordem de
conclusão pode mudar.
O perfil `custom` mostra a próxima data de liquidação no log. O perfil `shutdown` calcula o total recebido e fecha a
aplicação sem abrir um servidor HTTP.

## Consulte o Javadoc dos exemplos

O resumo de cada pacote explica como executar o exemplo e qual resultado observar.
Para incluir as classes com visibilidade de pacote, execute na raiz do repositório

```powershell
.\mvnw.cmd -pl chronel-demo -am "-DdetectOfflineLinks=false" compile javadoc:javadoc-no-fork
```

No Linux ou macOS, use `./mvnw -pl chronel-demo -am -DdetectOfflineLinks=false compile javadoc:javadoc-no-fork`.
Abra `chronel-demo/target/reports/apidocs/index.html` no navegador.

O [JobLog](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/support/JobLog.java) registra o
nome da thread e indica se ela é virtual.
Compare `thread=DEFAULT-` no perfil `pools` com `virtual=true` no perfil `virtual`.

## Experimente o perfil padrão

Abra [examples.http](../../chronel-demo/examples.http) no IntelliJ IDEA ou execute os comandos abaixo em outro terminal
PowerShell. Use o perfil padrão. Os [dados de exemplo](../../chronel-demo/src/main/resources/demo.sql) incluem cinco
faturas em reais e três assentos. As entregas e as baixas ficam no H2 local. Reinicie a aplicação para restaurar os
dados.

```powershell
$base = 'http://127.0.0.1:8080'
```

### `enqueue` · Entregue uma fatura

[InvoiceDelivery](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/enqueue/InvoiceDelivery.java)
agenda a tarefa e cria a entrada na caixa de entrega local na mesma transação. O POST devolve HTTP 202 e a chave da
tarefa. Use o ID para consultar a entrega mesmo depois que o worker remover a tarefa da fila.

```powershell
$key = Invoke-RestMethod -Method Post "$base/invoices/1001/send"
Invoke-RestMethod "$base/deliveries/$($key.id)"
```

A fatura 1001 pertence ao cliente 123 e totaliza R$ 120,00. Repita o GET se `deliveredAt` ainda estiver vazio. Uma nova
execução da mesma tarefa preserva o horário original. Outro POST cria uma entrega independente.

### `recurring` · Consulte um extrato recorrente

[CustomerStatements](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)
agenda o cálculo do saldo de cada cliente de forma independente. Antes do primeiro cálculo, a API devolve HTTP 204. Após
oito segundos, o extrato do cliente 456 mostra R$ 50,00 em aberto.

```powershell
Invoke-RestMethod "$base/jobs/customers/456/statement"
```

Use os [controles por cliente](#agendamentos-e-controle-por-cliente) para pausar e retomar um único extrato.

### `cron` · Dê baixa em uma fatura

[InvoiceReconciliation](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/cron/InvoiceReconciliation.java)
confere as diferenças a cada segundo. A fatura 1002 tem um pagamento parcial e a 1004 ainda não recebeu nenhum
pagamento.

```powershell
(Invoke-RestMethod "$base/reconciliation").differences
Invoke-RestMethod -Method Post "$base/invoices/1002/settle"
Start-Sleep -Seconds 2
(Invoke-RestMethod "$base/reconciliation").differences
```

Depois da baixa, só a fatura 1004 deve aparecer. O próximo extrato do cliente 456 terá saldo zero. As duas tarefas
consultam os mesmos dados em intervalos diferentes.

### `schedulers` · Baixe as exportações trimestrais

[QuarterlyExports](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/QuarterlyExports.java)
envia quatro exportações CSV de 2025 para um pool com duas threads. Outra tarefa publica a lista de trimestres
disponíveis a cada dez segundos. Use o perfil `pools`, `primary` ou `single`.

```powershell
Invoke-RestMethod "$base/exports"
(Invoke-WebRequest -UseBasicParsing "$base/exports/1.csv").Content
```

O primeiro trimestre contém apenas as faturas 1001 e 1002. O CSV traz os valores originais das faturas,
independentemente dos pagamentos.

### `schedule` · Reserve um assento por 30 segundos

[SeatReservations](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/SeatReservations.java)
salva a reserva e agenda a liberação na mesma transação. Confirme A2 antes do prazo e deixe A1 sem confirmação.

```powershell
Invoke-RestMethod -Method Post "$base/seats/A1/hold"
$hold = Invoke-RestMethod -Method Post "$base/seats/A2/hold"
Invoke-RestMethod -Method Post "$base/holds/$($hold.id)/confirm"
Invoke-RestMethod "$base/seats"
Start-Sleep -Seconds 32
Invoke-RestMethod "$base/seats"
```

No início, só A3 está livre. A1 volta à lista quando o worker libera o assento. Uma segunda tentativa de reservar um
assento ocupado devolve HTTP 409. A tarefa de expiração confere o ID e a confirmação da reserva para proteger reservas
posteriores.

## Teste as retentativas e a retomada manual

```powershell
java -jar $jar --spring.profiles.active=retry --server.address=127.0.0.1
```

Abra [retry.http](../../chronel-demo/retry.http) em outra janela. A fatura 1002 começa parcialmente paga.
A emissão do recibo falha três vezes com intervalo de três segundos entre as tentativas. Quando a tarefa pausar, quite a
fatura 1002 e retome a tarefa com a chave original. Confira se a quarta tentativa preenche `issuedAt`.
No perfil `reject`, a recusa ocorre antes de o método começar e preserva o número de tentativas disponíveis.

## Atraso inicial do worker

Para aguardar dez segundos antes de começar a processar tarefas nos dois pools, execute

```powershell
java -jar $jar --chronel.startup-delay=10s
```

O padrão é `0s` em `application.properties`. A contagem começa quando o worker
termina de registrar as recorrências. Durante a espera, a aplicação aceita novos
agendamentos e mantém os horários originais. Ao fim do prazo, o worker começa a
buscar tarefas e a recuperar execuções expiradas.

## Escolha do scheduler

Para trocar de cenário, substitua `boot` pelo perfil desejado.

```powershell
java -jar $jar --spring.profiles.active=boot
```

| Perfil    | O que observar                                                                                                                                                               |
|-----------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `pools`   | A conciliação e a fatura avulsa usam o bean `taskScheduler` com prefixo `DEFAULT-`. Relatórios, exportações e extratos recorrentes compartilham as duas threads `SCHED-`.    |
| `single`  | O único bean `scheduledExecutor` também atende os métodos sem scheduler explícito. Todos usam `SCHED-`.                                                                      |
| `primary` | Ativa também `pools`. O bean com `@Primary` recebe os métodos sem scheduler, que passam a usar `PRIMARY-`. A seleção explícita continua em `SCHED-`.                         |
| `boot`    | `@EnableScheduling` ativa a configuração automática do Spring Boot. As duas threads usam `BOOT-`.                                                                            |
| `native`  | Um `ScheduledExecutorService` atende tanto a seleção por nome quanto a padrão em `NATIVE-`.                                                                                  |
| `virtual` | Sem beans de agendamento, os handlers mostram `thread=chronel-task-...` e `virtual=true`.                                                                                    |
| `reject`  | O pool recusa uma única submissão de propósito. Após o aviso `Scheduler rejected`, o Chronel libera a reserva e volta a adquirir a tarefa. Procure as execuções em `RETRY-`. |
| `invalid` | A inicialização falha de propósito porque o scheduler `missingScheduler` não existe.                                                                                         |

Veja
os [beans dos pools](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/SchedulerConfiguration.java)
e
o [handler de exportação CSV](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedulers/QuarterlyExports.java).
O índice usa o nome `scheduledExecutor` e as exportações usam o qualificador `finance` do mesmo pool.

Os [extratos por cliente](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)
usam o
placeholder `${demo.invoice.scheduler:}`. Para direcioná-las a `DEFAULT-` sem
mudar o relatório nem as exportações, use este comando.

```powershell
java -jar $jar --demo.invoice.scheduler=taskScheduler
```

## Agendamentos e controle por cliente

Na
inicialização, [CustomerStatements](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/recurring/CustomerStatements.java)
cria três recorrências com entrada tipada e UUIDv7 independente.

| Cliente | Periodicidade                                  |
|---------|------------------------------------------------|
| 123     | Taxa fixa de 5 segundos                        |
| 456     | Atraso de 8 segundos após a conclusão anterior |
| 789     | Cron a cada 15 segundos em `America/Sao_Paulo` |

Com a aplicação em execução, abra outro terminal. A primeira chamada ao
[JobController](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/schedule/JobController.java)
cria uma fatura
avulsa para daqui a 30 segundos. Cada chamada a `GET /jobs` agenda uma nova
fatura. A segunda chamada lista as chaves das recorrências.

```powershell
$url = 'http://localhost:8080/jobs'
Invoke-RestMethod -Uri $url
Invoke-RestMethod -Uri "$url/customers"
Invoke-RestMethod -Method Post -Uri "$url/customers/123/pause"
Start-Sleep -Seconds 16
Invoke-RestMethod -Method Post -Uri "$url/customers/123/resume"
```

Durante a pausa, os clientes 456 e 789 continuam executando. Uma execução já
iniciada pode terminar. Pausar e retomar retornam HTTP 204 e um cliente
desconhecido retorna HTTP 404.
Os [testes dos perfis](../../chronel-demo/src/test/java/io/github/robsonkades/chronel/demo/DemoProfilesTest.java)
verificam a seleção das threads e a rejeição simulada. Os
[testes HTTP](../../chronel-demo/src/test/java/io/github/robsonkades/chronel/demo/JobControllerTest.java) iniciam a
aplicação
em uma porta local aleatória e conferem os agendamentos no H2.

## Métricas

A demo inclui Spring Boot Actuator e o registro do Prometheus. Com o perfil
`pools`, abra um segundo terminal para conferir os dois pools e o tempo de
execução das exportações.

```powershell
$actuator = 'http://localhost:8080/actuator'
(Invoke-RestMethod "$actuator/metrics").names | Where-Object { $_ -like 'chronel.*' }
Invoke-RestMethod "$actuator/metrics/chronel.tasks.execution?tag=task:export&tag=outcome:success"
Invoke-RestMethod "$actuator/metrics/chronel.pool.capacity?tag=scheduler:scheduledExecutor"
(Invoke-WebRequest -UseBasicParsing "$actuator/prometheus").Content
```

O pool `scheduledExecutor` tem capacidade 2. O qualifier `finance` aponta para
o mesmo bean. As quatro exportações compartilham a série `task=export`.
No perfil `reject`, uma rejeição aumenta `chronel.tasks.rejected` e mantém
`chronel.tasks.retries` em zero.

### Acompanhar a fila no H2

Para testar a coleta opcional do banco, reinicie a demo com intervalo de dois segundos.

```powershell
java -jar $jar --chronel.metrics.database.enabled=true --chronel.metrics.database.refresh-interval=2s
```

No segundo terminal, pause uma recorrência e aguarde a próxima coleta.

```powershell
$customer = 'http://localhost:8080/jobs/customers/123'
Invoke-RestMethod -Method Post -Uri "$customer/pause"
Start-Sleep -Seconds 3
Invoke-RestMethod "$actuator/metrics/chronel.tasks.paused"
Invoke-RestMethod -Method Post -Uri "$customer/resume"
```

O indicador de pausadas deve mostrar 1. A mesma coleta atualiza
`chronel.tasks.pending` e `chronel.tasks.overdue`. O padrão é coleta desativada e
intervalo de 30 segundos. Para desligar todas as métricas do Chronel, use
`--chronel.metrics.enabled=false`. Consulte a [lista de métricas](configuration.md#métricas).
