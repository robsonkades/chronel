# Agende faturas e controle lembretes

[Documentação](README.md) · [English](../en/recipes.md)

Use estes exemplos em uma aplicação Spring Boot com o [starter e a fila instalados](installation.md). Coloque as duas
classes no mesmo pacote, dentro da área de busca de componentes da aplicação. Adicione a declaração do pacote antes dos
imports em cada arquivo. O handler imprime uma mensagem para testar os agendamentos sem contatar clientes.

## Registre um handler

Salve como `InvoiceJobs.java`. Registre uma única tarefa para o tipo `Invoice` ao usar o envio por tipo.

```java
import io.github.robsonkades.chronel.scheduler.ChronelTask;
import org.springframework.stereotype.Component;

@Component
public class InvoiceJobs {
    public record Invoice(long number) {}

    @ChronelTask("invoice.send.v1")
    public void send(Invoice invoice) {
        System.out.println("Processing invoice " + invoice.number());
    }
}
```

## Ofereça envio imediato, futuro e recorrente

Salve como `InvoiceService.java`. Os envios imediatos recebem IDs gerados. Os envios agendados usam um ID previsível. A
recorrência usa uma expressão cron de seis campos, com segundos no início e fuso horário explícito.

```java
import io.github.robsonkades.chronel.scheduler.ChronelScheduler;
import io.github.robsonkades.chronel.scheduler.Schedule;
import io.github.robsonkades.chronel.scheduler.TaskKey;
import java.time.Instant;
import java.time.ZoneId;
import org.springframework.stereotype.Service;

@Service
public class InvoiceService {
    private final ChronelScheduler scheduler;

    public InvoiceService(ChronelScheduler scheduler) {
        this.scheduler = scheduler;
    }

    public TaskKey sendNow(long number) {
        return scheduler.enqueue(new InvoiceJobs.Invoice(number));
    }

    public TaskKey sendLater(long number, Instant due) {
        return scheduler.schedule(
                new InvoiceJobs.Invoice(number), "invoice-" + number, due);
    }

    public TaskKey remindDaily(long number) {
        var rule = Schedule.cron("0 0 9 * * ?", ZoneId.of("America/Sao_Paulo"));
        return scheduler.scheduleRecurring(new InvoiceJobs.Invoice(number), rule);
    }

    public boolean pause(TaskKey key) {
        return scheduler.pause(key);
    }

    public boolean resume(TaskKey key) {
        return scheduler.resume(key);
    }
}
```

## Confira cada agendamento

Após a inicialização, chame estes métodos em um serviço da aplicação ou teste de integração com `InvoiceService service`
injetado. Importe `TaskKey` e `Instant` como no exemplo anterior.

```java
TaskKey now = service.sendNow(41);
TaskKey later = service.sendLater(42, Instant.now().plusSeconds(30));
TaskKey reminder = service.remindDaily(43);
boolean paused = service.pause(reminder);
```

- **Fatura 41** fica disponível após o commit. Procure `Processing invoice 41` no console.
- **Fatura 42** só pode começar a partir do horário solicitado. Até a conclusão com sucesso, o ID é `invoice-42`. Outro
  envio com a mesma chave enquanto a linha existir pode reverter a transação.
- **Fatura 43** tem uma agenda própria para as 9h no horário de São Paulo. O exemplo pausa essa agenda. Guarde a chave
  devolvida junto à assinatura do cliente autorizado. Chame `service.resume(reminder)` para retomar. Uma tarefa vencida
  pode executar imediatamente.

Faça cada chamada de criação uma vez por operação desejada. Repetir `remindDaily` cria outro lembrete. Para criar um
único lembrete entre réplicas, imponha unicidade à assinatura no banco de negócio e salve a chave na mesma transação do
envio.

Para esperar um intervalo após a conclusão, substitua a regra cron por
`Schedule.fixedDelay(java.time.Duration.ofMinutes(5))`. Para manter uma frequência fixa e pular horários perdidos, use
`Schedule.fixedRate(java.time.Duration.ofMinutes(5))`. Consulte [agendamento](scheduling.md)
e [retentativas seguras](best-practices.md) antes de trocar a impressão no console por um efeito real.
