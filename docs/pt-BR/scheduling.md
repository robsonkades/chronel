# Agende tarefas no Spring Boot

[Documentação](README.md) · [English](../en/scheduling.md)

[Instale a fila](installation.md) primeiro. Os exemplos mostram configurações independentes. Forneça os tipos e serviços
da sua aplicação.

## Registre métodos com anotações

Veja na
demo [uma tarefa anotada](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/enqueue/InvoiceDelivery.java)
e [um agendamento cron](../../chronel-demo/src/main/java/io/github/robsonkades/chronel/demo/examples/cron/InvoiceReconciliation.java).
O handler pode abrir uma transação Spring após o commit da aquisição.

```java
import io.github.robsonkades.chronel.scheduler.ChronelScheduled;
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class InvoiceJobs {
    record SendInvoice(long number) {
    }

    private final InvoiceService service;

    InvoiceJobs(InvoiceService service) {
        this.service = service;
    }

    @Transactional
    @ChronelTask("send-invoice")
    public void send(SendInvoice request) {
        service.send(request.number());
    }

    @ChronelScheduled(name = "reconcile", cron = "0 0 9 L * ?", zone = "America/Sao_Paulo")
    public void reconcile() {
        service.reconcile();
    }
}
```

Injete `ChronelScheduler` e use `scheduler.enqueue(request)` para disponibilizar a tarefa imediatamente,
`scheduler.schedule(request, when)` para agendar um horário futuro ou `scheduler.schedule(request, "order-42", when)`
para definir a chave.
As duas primeiras formas geram um UUIDv7. O envio por tipo exige exatamente uma tarefa registrada para a classe concreta
do objeto em tempo de execução.
Use o agendador após a descoberta das tarefas, por exemplo, em um `ApplicationRunner`. Chamadas durante a construção dos
beans podem falhar enquanto o registro ainda está incompleto.

Defina handlers em beans singleton que o Spring cria ao iniciar o contexto, sem inicialização tardia.
Os métodos devem ser síncronos, de instância, acessíveis pelo bean do Spring e retornar `void`. Evite métodos privados,
finais ou com `@Async`.
`@ChronelTask` recebe um argumento concreto. `@ChronelScheduled` não recebe argumentos.
Escolha `cron`, `fixedDelay = "30s"` ou `fixedRate = "1m"`. O Spring resolve expressões como `${jobs.interval}` na
inicialização.
O fuso padrão do cron é UTC. Se omitir o nome da recorrência, o padrão é `ClassName.methodName`.
Um nome explícito permanece estável quando a classe ou o método muda de nome.

## Limite a concorrência por tarefa

Use `maxConcurrency` em `@ChronelTask` para limitar as execuções simultâneas por nome de tarefa em cada instância da
aplicação. O limite funciona com threads virtuais e com agendadores do Spring, inclusive em um pool compartilhado.

```java
@ChronelTask(value = "data-extraction", maxConcurrency = 5)
public void extract(ExtractionRequest request) {
    extractionService.extract(request);
}
```

Com `chronel.workers=8` e capacidade suficiente no agendador, até cinco extrações podem ocupar vagas ao mesmo tempo.
Enquanto as cinco estiverem ocupadas, outras extrações ficam disponíveis no banco e o worker pode buscar outros tipos
de tarefa. A vaga é liberada após o processamento do resultado no banco, inclusive em caso de falha. Envios avulsos
e recorrências com o mesmo nome compartilham o limite.

O starter cria um `TaskWorker` por contexto Spring. Se você criar quatro workers com o mesmo `TaskRegistry`,
os quatro juntos poderão executar até cinco extrações. Já `chronel.workers` define a capacidade de cada worker.
Dois contextos com registros independentes poderão executar até dez extrações no total.

O padrão `0` mantém apenas os limites do worker e do agendador. Valores negativos impedem a inicialização.
Com um único worker, aumente `chronel.workers` do padrão `4` para pelo menos `5` para atingir cinco execuções.
Cada tarefa com limite positivo tem uma consulta de aquisição separada quando há vagas.
O esquema do banco permanece igual.

## Escolha um agendador do Spring

`@ChronelScheduled` e `@ChronelTask` aceitam `scheduler`. Informe o nome de um bean, um qualificador ou uma expressão de
propriedade.
A escolha vale para todas as instâncias do handler, inclusive as recorrências tipadas.

```java
@Configuration(proxyBeanMethods = false)
class Pools {
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var pool = new ThreadPoolTaskScheduler();
        pool.setPoolSize(4);
        pool.setThreadNamePrefix("default-");
        return pool;
    }

    @Bean
    ThreadPoolTaskScheduler scheduledExecutor() {
        var pool = new ThreadPoolTaskScheduler();
        pool.setPoolSize(2);
        pool.setThreadNamePrefix("SCHED-");
        return pool;
    }
}

@Component
class Jobs {
    @ChronelScheduled(fixedDelay = "5m")
    public void reconcile() {
        // Runs on taskScheduler.
    }

    @ChronelScheduled(scheduler = "scheduledExecutor", fixedRate = "1h")
    public void report() {
        // Shares the two SCHED- threads with invoice delivery.
    }

    @ChronelTask(value = "invoice", scheduler = "${jobs.invoice.pool:scheduledExecutor}")
    public void send(InvoicePayload input) {
        // Runs on the configured pool.
    }
}
```

O Spring inicializa e destrói os beans. Um nome explícito deve identificar um `TaskScheduler` ou
`ScheduledExecutorService` quando o worker inicia.
Um qualificador desconhecido ou ambíguo impede a inicialização.
Sem qualificador, o Chronel procura um `TaskScheduler` único ou primário. Se houver vários, tenta o nome convencional
`taskScheduler`.
Também aceita um `ScheduledExecutorService` padrão. Se não encontrar um agendador padrão, executa o handler em uma
thread virtual própria.
Os beans registrados por código seguem a mesma regra.

**Um único agendador personalizado também se torna o padrão.**
Ao atualizar uma aplicação que já usa o agendamento do Spring, confira a concorrência dos handlers.
O agendador configurado automaticamente pelo Spring Boot participa da seleção quando presente.
O Chronel dispensa `@EnableScheduling`, preserva o pool da aplicação e não cria um segundo disparo do Spring para o
método recorrente.

O worker alterna entre grupos de tarefas com vagas. Todos os pools do worker compartilham o limite `chronel.workers`.
Para `ThreadPoolTaskScheduler` com `ScheduledThreadPoolExecutor` ou para um `ScheduledThreadPoolExecutor` registrado
diretamente, o número de reservas também respeita o tamanho básico do pool.
Outros executores podem ocultar a capacidade. Trabalho externo no mesmo pool pode atrasar o início.
Mantenha a política padrão que lança exceção quando o pool rejeita uma tarefa.
O Chronel libera reservas rejeitadas ou ainda na fila após um intervalo de heartbeat sem gastar uma tentativa.
Exceções do handler seguem a política de retentativas. Busca de trabalho, renovação, recuperação e conclusão ocorrem
fora dos pools da aplicação.
A seleção do agendador dispensa alterações no esquema.

## Agende uma recorrência por cliente

O mesmo handler tipado atende tarefas avulsas e recorrentes. Com um método `@ChronelTask("invoice")` que recebe
`InvoicePayload(long customerId)`,
envie uma agenda independente para cada cliente.

```java
TaskKey first = scheduler.scheduleRecurring(
        new InvoicePayload(123L),
        Schedule.cron("0 0 9 * * ?", ZoneId.of("America/Sao_Paulo"))
);
TaskKey second = scheduler.scheduleRecurring(
        new InvoicePayload(456L),
        Schedule.fixedRate(Duration.ofMinutes(5))
);

scheduler.pause(first);  // Customer 456 keeps running.
scheduler.resume(first);
```

Cada chamada cria um UUIDv7 novo, mesmo com entradas idênticas. Guarde a `TaskKey` devolvida para controlar aquela
instância.
O JSON e a agenda ficam na mesma linha de `chronel_task` e sobrevivem a reinicializações em um banco persistente.
A primeira execução ocorre no próximo horário do cron ou um intervalo completo após o envio.
A taxa fixa mantém a referência original e pula horários perdidos.
Use `Schedule.fixedDelay(Duration.ofMinutes(5))` para esperar cinco minutos após a conclusão.
Em caso de falha, o worker tenta o mesmo payload antes de avançar para a próxima ocorrência.

Se vários handlers receberem o mesmo tipo, passe o bean `Task.OneTime<T>` explicitamente em
`scheduler.scheduleRecurring(task, input, schedule)`.
Apenas agendas de `Schedule.cron`, `Schedule.fixedRate` e `Schedule.fixedDelay` podem ser persistidas.
Os beans `Task.Recurring` aceitam funções de agendamento personalizadas.

## Registre beans por código

Use essa opção para referências tipadas explícitas ou vários handlers por classe de entrada.
Forneça um tipo de referência a `Task.OneTime`. Para inteiros, use `Integer.class`. Tipos primitivos como `int.class`
falham na construção.
Registre cada nome apenas uma vez entre os dois estilos. O nome identifica o mesmo handler e tipo de entrada entre
versões.
Use outro nome se houver uma mudança incompatível.

```java
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.Task;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.ZoneId;

@Configuration(proxyBeanMethods = false)
class InvoiceTasks {
    record Invoice(long number) {
    }

    @Bean
    Task.OneTime<Invoice> sendInvoice(InvoiceService service) {
        return new Task.OneTime<>("send-invoice", Invoice.class, service::send);
    }

    @Bean
    Task.Recurring reconcile(InvoiceService service) {
        ZoneId zone = ZoneId.of("America/Sao_Paulo");
        Schedule schedule = Schedule.cron("0 0 9 L * ?", zone);
        return new Task.Recurring("reconcile", schedule, service::reconcile);
    }
}
```

Injete `ChronelScheduler` e o bean `Task.OneTime<Invoice>` registrado.
Chame `scheduler.schedule(sendInvoice, "order-42", invoice, when)` com um `Instant`.
Um quinto argumento opcional define a prioridade. O horário mais cedo prevalece. Em caso de empate, prevalece a maior
prioridade.
Use a `TaskKey` devolvida em `pause` e `resume`. Apenas `Task.Recurring` e `@ChronelScheduled` usam o ID fixo
`recurring`.
A pausa impede novas aquisições e permite que a tentativa em andamento termine.

Consulte [execução e encerramento](execution.md) para entender retentativas e recuperação.
