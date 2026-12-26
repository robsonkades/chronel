# Limites de segurança

[Documentação](README.md) · [English](../en/security.md)

Use o agendador em uma aplicação confiável. Antes de chamar o Chronel, autorize cada operação considerando quem a
solicita e o recurso específico.
A `TaskKey` identifica uma linha. Quem consegue enviar tarefas pelo banco pode fornecer dados a um handler registrado.
Restrinja a escrita no banco a produtores e workers confiáveis. Isole aplicações que não confiam umas nas outras em
domínios de segurança distintos no banco.
O registro seleciona handlers e não controla o acesso por cliente.

`pause` e `resume` devolvem `false` para nomes ausentes do registro local.
Um controlador que antes gerenciava tarefas de outra aplicação precisa delegar essas operações a uma aplicação
autorizada com as definições correspondentes.

## Dados armazenados e atualizações

- Use DTOs concretos com os campos necessários. O Chronel serializa o tipo de entrada declarado com uma cópia privada da
  configuração Jackson da aplicação.
  Desativa a tipagem global padrão e rejeita IDs de tipo com nomes de classe. Na raiz, `@JsonTypeInfo` com `CLASS` ou
  `MINIMAL_CLASS` impede o registro na inicialização.
  Para DTOs polimórficos, registre nomes lógicos explícitos. Revise serializadores, desserializadores, mix-ins e
  resolvedores de tipo personalizados como código da aplicação.
  Campos exclusivos de uma subclasse podem ser omitidos ao usar o tipo base.
- Envie um único valor JSON com chaves únicas por objeto. O Chronel rejeita chaves duplicadas durante a serialização,
  antes da inserção.
  Nas linhas existentes, chaves duplicadas, JSON inválido ou entrada nula causam falha antes de chamar o handler tipado.
  O worker segue a política normal de falhas.
  Revise as linhas antes da atualização, especialmente JSON com nomes de classes ou acima do limite configurado. Alinhe
  versões e limites entre produtores e workers.
- A verificação de tamanho ocorre após a serialização e antes da desserialização. O JDBC pode já ter carregado o texto
  em memória.
  Limite as requisições na entrada da aplicação. A coluna pode impor limite menor, como `VARCHAR(65535)` no esquema do
  H2.
- O cron aceita até 4.096 unidades UTF-16 incluindo espaços e 128 itens por campo. A recorrência persistida, incluindo
  prefixo e fuso, aceita até 4.608 unidades.
  Migre regras maiores antes da atualização. Uma regra inválida pode impedir a conclusão e levar a novas tentativas.
- Evite dados identificáveis em nomes de definições e agendadores. Os logs do worker informam a definição e a classe da
  exceção, sem mensagens da exceção ou rastros de pilha.
  Trate separadamente os logs da aplicação, o rastreamento JDBC e as métricas personalizadas.
  Guarde referências em vez de segredos nos dados das tarefas. O esquema armazena o payload como texto.
