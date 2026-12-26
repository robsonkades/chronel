# Distribua a carga entre instâncias

[Documentação](README.md) · [English](../en/scalability.md)

Use o mesmo banco e esquema para uma fila lógica. Os workers coordenam a execução com bloqueios de linhas e reservas
temporárias. Cada tentativa recebe um token de posse. Um worker que perdeu a posse não consegue confirmar a tentativa
anterior, mas os efeitos externos podem já ter ocorrido.

## Separe o envio da execução

Em uma instância da API destinada apenas a enviar, pausar ou retomar tarefas, mantenha o starter ativo e configure a
propriedade abaixo.

```properties
chronel.worker-enabled=false
```

A API de envio continua exigindo as definições locais. Essa instância não consulta a fila, não recupera tentativas
vencidas nem registra recorrências estáticas. Os workers remotos descobrem os envios confirmados ao consultar o banco.

Em cada instância de processamento, implante as definições correspondentes e use o mesmo modo de aquisição e política de
reservas.

```properties
chronel.worker-enabled=true
chronel.workers=4
chronel.batch-size=4
```

Duas instâncias assim oferecem até oito vagas simultâneas com o worker único padrão por contexto. Um pool menor do
Spring ou uma dependência lenta pode limitar a concorrência útil. `chronel.workers` é local. Controle separadamente
qualquer cota compartilhada dos serviços externos.

## Evite criar agendas extras

Definições recorrentes estáticas usam a mesma chave `(name, "recurring")` entre workers compatíveis. Cada chamada a
`scheduleRecurring` cria uma chave nova. Chamá-la na inicialização de cada réplica cria agendas independentes. Crie a
agenda e guarde a chave em uma única transação de negócio com um ID de assinatura único. Veja
os [exemplos práticos](recipes.md).

## Adicione uma réplica com segurança

1. Confira a compatibilidade dos DTOs, os relógios e a disponibilidade de conexões para outro pool. Se os conjuntos de
   handlers diferirem, garanta que pelo menos um worker ativo atenda cada nome.
   O [registro](databases.md#registro-indexado-opcional) filtra nomes e não atribui posse exclusiva a um nó.
2. Inicie uma segunda réplica em uma fila de teste. Envie tarefas avulsas distintas pelo produtor e confira os efeitos
   pelo ID de negócio. Compare a atividade por instância, as tarefas vencidas e as esperas do banco.
3. Encerre um worker normalmente. Confirme que outro worker compatível atende as novas tarefas. Em um teste separado em
   homologação, simule uma interrupção abrupta e aguarde o vencimento da reserva, a verificação de recuperação e o
   atraso da retentativa.
4. Mantenha a réplica se houver ganho de vazão ou redução do atraso dentro dos limites do banco. Se os bloqueios ou as
   esperas por conexão aumentarem, restaure a quantidade anterior e [ajuste um limite por vez](performance-tuning.md).
