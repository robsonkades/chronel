# Boas práticas para tarefas confiáveis

[Documentação](README.md) · [English](../en/best-practices.md)

Use esta lista ao revisar um handler que altera dados de negócio ou chama outro sistema.

## Defina a operação de negócio

- Dê ao handler um nome estável, como `invoice.send.v1`. Nomes e IDs diferenciam maiúsculas e minúsculas e aceitam de 1
  a 128 letras ASCII, dígitos ou caracteres de `_.:-`. Se o payload mudar de forma incompatível, crie outra definição e
  mantenha a anterior até esvaziar a fila dela.
- Use um DTO concreto e pequeno, com um identificador de negócio estável. Guarde referências a dados sensíveis.
  Mantenha [contratos e limites de JSON](security.md) compatíveis entre produtores e consumidores.
- Registre a definição também nos produtores que enviam ou controlam suas tarefas. Faça o envio após a descoberta dos
  handlers, por exemplo em um `ApplicationRunner`. Se duas definições aceitarem a mesma classe, passe o
  `Task.OneTime<T>` registrado explicitamente.

## Grave a tarefa junto com a alteração de negócio

Se todo pedido precisar gerar uma tarefa, salve o pedido e chame `scheduler.schedule(...)` na mesma transação Spring,
com a mesma fonte de dados e o mesmo gerenciador de transações. Force um rollback em teste e confirme que nenhuma das
gravações persistiu. O handler executa depois, fora dessa transação.

Um ID explícito pode impedir duas linhas ativas com a mesma chave. Uma inserção duplicada pode reverter a transação de
quem chamou. A conclusão de uma tarefa avulsa remove a linha e libera a chave. Mantenha a deduplicação permanente no
domínio de negócio.

## Evite efeitos duplicados nas retentativas

Considere uma fatura enviada com sucesso logo antes de o worker perder a reserva. Outro worker pode repetir a operação.

1. Derive um ID estável da fatura e do período de cobrança. Uma recorrência reutiliza a `TaskKey` em vários períodos.
   Usar apenas essa chave impediria o envio das próximas faturas.
2. Para um efeito restrito ao banco, imponha unicidade ao ID da operação e aplique a alteração na mesma transação. Para
   um serviço externo, reutilize a chave de idempotência do provedor quando disponível. Confira resultados incertos
   antes de reenviar.
3. Retorne apenas após concluir o trabalho. Propague falhas que devem provocar retentativas. Uma chamada assíncrona sem
   espera pode falhar depois que o Chronel já registrou sucesso.
4. Em ambiente de teste, simule uma falha após o efeito e antes da confirmação. Verifique que o efeito de negócio
   ocorreu uma única vez entre as tentativas.

## Controle retentativas e encerramento

Defina limites de espera nas chamadas de rede e no banco. A reserva pode ser renovada durante a execução, portanto
`chronel.lease-duration` não limita a duração do handler. Uma pausa impede novas aquisições, mas uma tentativa já
reservada ainda pode terminar. Autorize cada operação de controle sobre o recurso atual.

Consulte [execução e encerramento](execution.md) para entender o esgotamento das tentativas e
os [exemplos práticos](recipes.md) para ver o código.
