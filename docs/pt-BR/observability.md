# Monitore o Chronel com Prometheus e Grafana

[Documentação](README.md) · [English](../en/observability.md)

## Confira o endpoint de métricas

Use o Spring Boot Actuator com o registro Prometheus do Micrometer e um `MeterRegistry` único ou primário. Restrinja o acesso aos endpoints de gerenciamento antes de expô-los. A [demo](demo.md#métricas) inclui as duas dependências.

Ative a coleta da fila em **uma instância por fila compartilhada**. Cada coleta lê a tabela inteira. Mantenha `chronel.metrics.database.enabled=false` nas demais réplicas.

```properties
chronel.metrics.enabled=true
chronel.metrics.database.enabled=true
chronel.metrics.database.refresh-interval=30s
management.endpoints.web.exposure.include=health,metrics,prometheus
```

Envie uma tarefa e consulte `/actuator/prometheus` no servidor de gerenciamento. Procure `chronel_tasks_execution_seconds_count` após a execução do handler. Aguarde um intervalo de coleta para conferir `chronel_tasks_overdue`. Uma amostra ausente ou com `NaN` não significa que a fila está vazia. Na [demo com H2](demo.md#acompanhar-a-fila-no-h2), pause o cliente 123, confira se `chronel_tasks_paused` chega a 1 e retome a execução.

## Monte um painel

Configure o Prometheus para coletar o endpoint protegido e conecte a [fonte de dados Prometheus do Grafana](https://grafana.com/docs/grafana/latest/datasources/prometheus/). Os exemplos pressupõem um job de coleta chamado `chronel` para uma única implantação. Substitua o seletor pelo seu e filtre por ambiente se o Prometheus for compartilhado.

**Tentativas por segundo, por tarefa e resultado.** Mesmo após o sucesso do handler, o commit pode falhar. Para medir confirmações, instrumente a transação ou confira os registros de negócio.

```promql
sum by (task, outcome) (
  rate(chronel_tasks_execution_seconds_count{job="chronel"}[5m])
)
```

**Atraso médio até o início em segundos nos últimos cinco minutos.** Denominador zero indica ausência de observações. Para obter o P95, habilite faixas de histograma adequadas e confirme a exportação. A média não permite determinar um percentil.

```promql
sum by (task) (rate(chronel_tasks_delay_seconds_sum{job="chronel"}[5m]))
/
sum by (task) (rate(chronel_tasks_delay_seconds_count{job="chronel"}[5m]))
```

**Recuperações por instância nos últimos 15 minutos.** Compare os picos com pausas da JVM, reinicializações, esperas JDBC e renovações mais lentas. Consulte as [funções do Prometheus](https://prometheus.io/docs/prometheus/latest/querying/functions/) para entender taxas e contadores.

```promql
sum by (instance) (increase(chronel_tasks_recovered_total{job="chronel"}[15m]))
```

Adicione `chronel_pool_available` por agendador e instância, `chronel_tasks_rejected_total`, `chronel_tasks_retries_total` e os indicadores coletados no banco. Confira as [definições das métricas](configuration.md#métricas) antes de agregá-las. Uma tarefa pendente pode estar agendada para o futuro. Uma tarefa vencida já atingiu o horário de execução.

## Alerte sobre acúmulo persistente

Esta [regra do Prometheus](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/) é um exemplo. Ajuste o limite e a duração conforme o tráfego observado e a meta de atraso. Carregue a regra pela configuração de regras do Prometheus.

```yaml
groups:
  - name: chronel
    rules:
      - alert: ChronelOverdueTasks
        expr: chronel_tasks_overdue{job="chronel"} > 100
        for: 10m
        labels:
          severity: warning
```

Monitore separadamente o alvo da coleta e o coletor do banco. Uma série ausente não dispara a regra de acúmulo. Em homologação, teste a entrega da notificação com um acúmulo controlado. Retome o processamento e confirme que o alerta foi resolvido. Se persistir, siga o [guia de diagnóstico](troubleshooting.md).
