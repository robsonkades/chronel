# Implante o Chronel em produção

[Documentação](README.md) · [English](../en/production-guide.md)

Esta lista pressupõe um banco persistente compartilhado entre produtores e workers. Comece com uma fila padrão e
os [valores padrão](configuration.md) explícitos abaixo. Para uma fila striped, use o modo de aquisição correspondente.

```properties
chronel.enabled=true
chronel.worker-enabled=true
chronel.acquisition=auto
chronel.workers=4
chronel.batch-size=4
chronel.batch-completions=false
chronel.poll-interval=1s
chronel.heartbeat-interval=10s
chronel.lease-duration=60s
chronel.max-attempts=3
chronel.retry-delay=30s
```

## Antes de liberar o tráfego

- [ ] Aplique a [migração do esquema](database-migrations.md) antes de iniciar produtores ou workers. Confira o esquema
  de destino e valide o acesso com a conta da aplicação.
- [ ] Confirme a fonte de dados JDBC, o gerenciador de transações e o mapper Jackson. Em homologação, reverta uma
  transação de negócio que envia uma tarefa e confira se nenhuma linha ficou na fila.
- [ ] Alinhe nomes, versões de payload, fusos horários, limites e política de tentativas entre produtores e workers. Use
  `chronel.worker-enabled=false` nas [instâncias que só produzem tarefas](scalability.md).
- [ ] Revise a [autorização e o tratamento de dados](security.md). Com recursos de teste, confira que um cliente não
  consegue pausar a tarefa de outro.
- [ ] Defina tempos limite para chamadas externas. Verifique a [idempotência das retentativas](best-practices.md).
  Reserve tempo para o handler mais longo e a transação de conclusão durante o encerramento.
- [ ] Verifique [métricas](observability.md), encaminhamento dos alertas e conexões disponíveis no banco com as réplicas
  antigas e novas em execução.

## Valide a implantação em homologação

| Teste                                                          | Resultado esperado                                                                                            |
|----------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------|
| Agende uma tarefa avulsa para um horário futuro conhecido      | A linha existe antes do horário. Após o sucesso, o efeito está visível e a linha foi removida.                |
| Pause e retome uma recorrência antes da primeira execução      | As demais instâncias continuam executando. A mesma chave pode voltar a executar após a retomada.              |
| Faça um handler de teste falhar uma vez                        | O worker tenta a mesma entrada após o atraso configurado. O sucesso remove a linha avulsa.                    |
| Encerre normalmente um worker com uma tarefa ativa             | Novas admissões param. O handler ativo e seu commit podem terminar.                                           |
| Interrompa à força um worker isolado de teste após a aquisição | Um worker compatível pode recuperar a reserva vencida. Confira as tentativas restantes e o efeito de negócio. |

## Implante e reverta uma versão

Implante consumidores compatíveis antes de liberar novos payloads. Comece com um worker atualizado. Compare atraso,
resultados confirmados, recuperações e tarefas vencidas com a referência anterior antes de adicionar réplicas.
`chronel.startup-delay` adia a consulta e a recuperação após registrar as recorrências. Ele não substitui a migração.

Se as falhas aumentarem, suspenda a produção dos payloads afetados. Aguarde o encerramento dos novos workers e confira
se a versão anterior entende todos os payloads pendentes e o esquema. Reverta o código apenas se houver compatibilidade.
Caso contrário, mantenha o processamento afetado parado e siga
o [procedimento de recuperação do esquema](database-migrations.md#atualize-ou-recupere-a-fila). Confira os efeitos
externos antes de retomar.

Para solicitar o encerramento de dentro de um handler, injete `ChronelShutdown`, chame `request()` e retorne. Consulte
o [encerramento ordenado](execution.md#encerramento-ordenado).
