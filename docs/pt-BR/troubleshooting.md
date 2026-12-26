# Diagnostique uma tarefa que não executou

[Documentação](README.md) · [English](../en/troubleshooting.md)

Comece pela `TaskKey` devolvida em um envio cuja transação foi confirmada. Confira ambiente, esquema e relógio do banco.
Use uma conta de leitura para a inspeção. Substitua a chave de exemplo pela sua e use parâmetros ao consultar pelo
código da aplicação.

```sql
SELECT task_name, task_id, scheduled_time, execution_time, paused,
       picked, last_heartbeat, consecutive_failures, last_failure
FROM chronel_task
WHERE task_name = 'invoice.send.v1' AND task_id = 'invoice-42';
```

`scheduled_time` indica o horário nominal. `execution_time` determina quando a tentativa atual pode começar e pode mudar
após uma falha. Compare os horários no mesmo fuso. No MySQL, confira se a conexão usa UTC.

## Leia a linha antes de agir

| Observação                       | O que conferir                                                                                         | Ação segura                                                                                                           |
|----------------------------------|--------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------|
| Linha ausente                    | A transação de envio foi confirmada? Uma tarefa avulsa pode já ter terminado?                          | Confira o efeito de negócio antes de reenviar. O Chronel não mantém histórico permanente de conclusões.               |
| `paused` ativo                   | Confira ações do operador, número de falhas e validade da agenda.                                      | Corrija a causa, valide a autorização e chame `resume(key)`. Uma tarefa vencida pode iniciar imediatamente.           |
| `execution_time` no futuro       | Compare com o horário desejado e `chronel.retry-delay`.                                                | Aguarde o horário ou corrija a lógica de envio.                                                                       |
| Vencida, sem pausa e sem reserva | Confira ativação do worker, atraso inicial, nomes registrados e vagas no pool.                         | Restabeleça um worker compatível e observe se as pendências diminuem.                                                 |
| `picked` ativo                   | Observe `last_heartbeat` por vários intervalos e confira os logs da instância responsável.             | Aguarde o término ou o vencimento da reserva. Um worker com a definição correspondente precisa recuperar a tentativa. |
| Falhas repetidas                 | Confira classe da exceção, logs da aplicação, versão do payload e tempos limite dos serviços externos. | Corrija a causa antes de retomar uma tarefa que esgotou as tentativas. Uma recorrência pode já ter avançado.          |

Nunca libere uma reserva limpando `picked`, tokens ou campos de heartbeat manualmente. O handler original ainda pode
estar ativo. Consulte [posse e retentativas](execution.md).

## Se a aplicação falhar na inicialização

- **Bean de agendamento ausente.** Confira `chronel.enabled`, a configuração automática e se o Spring tem uma fonte
  `DataSource` única ou primária. Verifique gerenciador de transações, template JDBC e mapper Jackson.
- **Tabela, coluna ou índice ausente.** Compare o esquema ativo com o [instalador](database-migrations.md) e o modo de
  aquisição. Mudar a propriedade sozinha não cria os objetos do modo striped.
- **Agendador não encontrado ou definição duplicada.** Confira qualificadores, perfis, registro de singletons na
  inicialização e nomes únicos. A [demo](demo.md#escolha-do-scheduler) inclui um perfil inválido propositalmente.

## Se houver lentidão ou falha de controle

O retorno `false` de `pause` ou `resume` pode indicar que a linha não existe ou que a definição está ausente no registro
local. Confira os dois componentes da chave e a aplicação local antes de tentar novamente.

Se o atraso crescer, compare [disponibilidade dos pools, rejeições e recuperações](observability.md) com as esperas por
conexão no banco. Uma rejeição do agendador pode liberar a reserva sem gastar uma tentativa do handler. Para investigar,
reúna intervalo de tempo, nome da tarefa, chave anonimizada, versão implantada e métricas relevantes. Exclua payloads,
credenciais e tokens de posse.
