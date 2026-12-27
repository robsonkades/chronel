# Estruturas de fila e modos de aquisição

[Documentação](README.md) · [English](../en/databases.md)

Comece pelo [instalador do seu banco](installation.md#instale-a-fila).
Para ordenar a fila inteira, use a estrutura padrão. Nas filas striped, a ordenação vale dentro de cada faixa.

## Um modelo de fila para todos os bancos

Os quatro scripts padrão criam uma tabela `chronel_task` com 16 campos lógicos, chave `(task_name, task_id)` e uma
restrição de posse.
`ChronelScheduler`, `TaskWorker` e `TaskStore` compartilham as regras de envio, retentativa, recuperação de reservas e
recorrência.
`TaskGateway` adapta relógios, tipos, bloqueios e operações em lote a cada banco.

PostgreSQL e SQL Server indexam tarefas disponíveis por horário, prioridade e chave.
No PostgreSQL, `chronel_expired` inclui apenas os sinais de vida das reservas ativas. O SQL Server indexa
`(picked, last_heartbeat)`.
MySQL e H2 incluem os indicadores de elegibilidade no índice de horário.
Os quatro scripts padrão aceitam o [registro indexado opcional](#registro-indexado-opcional) e, por padrão, criam apenas
a fila.
Os dois scripts striped já incluem o registro.

Os testes nos três bancos de servidor usaram READ COMMITTED. Valide mudanças de isolamento no banco de destino.
No MySQL, armazene horários em UTC.

Os scripts padrão criam tabelas, restrições e índices. A aquisição padrão lê a hora do servidor e a usa em
`execution_time <= ?`.
O Java gera um UUIDv7 por linha bloqueada. Uma nova leitura do relógio após o bloqueio inicia a validade das reservas.
As leituras e gravações ocorrem na mesma transação. O PostgreSQL combina as chaves bloqueadas com linhas `VALUES`
parametrizadas, até 8.192 por comando.
MySQL e SQL Server usam atualizações JDBC em lote por chave primária.

No SQL Server, mantenha as opções Unicode padrão do driver. Nas consultas e gravações, o gateway usa `VARCHAR(128)` para
os parâmetros ASCII de nome e ID, o que permite a busca pelos índices.
O JSON usa parâmetros Unicode e fica em `NVARCHAR(MAX)`. Essa tipagem dispensa alterar o esquema ou o driver de todo o
pool.

## Aquisição opcional no SQL Server

Use `chronel.acquisition=sqlserver-output` para selecionar, iniciar e gravar as reservas em uma única chamada JDBC
dentro da transação.
Antes de habilitar essa opção, confira se existe o índice filtrado `chronel_due`.
Use `auto` se o nome for diferente ou se um gatilho de atualização ativo impedir a consulta.

Ao buscar um único nome de tarefa com READ_COMMITTED_SNAPSHOT ativo, o gateway consulta primeiro o menor horário
elegível para esse nome no índice filtrado.
Essa leitura faz parte da mesma chamada e limita apenas a consulta com bloqueio daquela busca.
Na próxima consulta, uma retomada ou um envio tardio pode antecipar o limite. A validação da elegibilidade e da posse
continua sob bloqueio.
O gateway verifica a configuração do banco na inicialização. As demais seleções mantêm a consulta original.

A chamada lê o relógio do servidor, bloqueia até 512 linhas elegíveis e lê novamente o relógio para iniciar as reservas.
O Java fornece um UUIDv7 por vaga. A atualização verifica a versão bloqueada e devolve o payload, o horário e a posição
via `OUTPUT`.
O gateway restaura a ordem da seleção antes de devolver as reservas. O handler começa após o commit.
Para manter o limite anterior, defina `chronel.batch-size` como 256 ou menos. As conclusões continuam em páginas de 256.
Lotes maiores podem exigir mais consultas. Volte a `auto` para usar as atualizações JDBC em lote. Ambos aceitam
`chronel.batch-completions`.

## Registro indexado opcional

Para uma fila padrão nova ou existente, execute o comando do banco e depois o script padrão **na mesma sessão do
banco**.
Só então configure `chronel.acquisition=registry` na aplicação. A propriedade do Spring, sozinha, não configura a sessão
do instalador.

| Banco       | Execute antes do script                                                |
|-------------|------------------------------------------------------------------------|
| H2 ou MySQL | `SET @chronel_acquisition = 'registry';`                               |
| PostgreSQL  | `SET chronel.acquisition = 'registry';`                                |
| SQL Server  | `EXEC sys.sp_set_session_context N'chronel.acquisition', N'registry';` |

Mantenha a mesma collation para o nome da tarefa nas duas tabelas. O modo `postgresql-join` continua válido e usa a
mesma tabela.
O SQL Server faz a reserva em uma única chamada e requer `chronel_due` nesse modo.

Cada worker publica o conjunto ordenado de nomes em uma transação.
A aquisição e a recuperação filtram pelo ID do registro. Nós com os mesmos nomes reutilizam esse ID.
Cada pool pode selecionar um subconjunto. O registro não armazena payloads, tentativas nem reservas.
Conceda SELECT e INSERT em `chronel_registry` aos workers e também UPDATE para os upserts de MySQL e H2.
Remova um registro obsoleto somente após parar todos os workers que o utilizam.

## SQL Server com recorrências frequentes

Para um banco novo com muitas tarefas curtas e recorrentes,
o [script striped](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-striped.sql)
cria fila, registro e sequência.
Use `chronel.acquisition=sqlserver-striped` e `chronel.batch-completions=true`.
A chave lógica permanece igual. Uma coluna calculada atribui uma faixa estável de 0 a 31 conforme o ID.
A sequência compartilhada `chronel_turn` alterna a faixa inicial entre JVMs. Conceda UPDATE nessa sequência aos workers.
Saltos na sequência mudam apenas o ponto inicial. Todos os workers atendem todas as faixas.
Cada consulta devolve até 512 tarefas da primeira faixa com linhas elegíveis. **Horário, prioridade e chave ordenam
apenas as tarefas da faixa selecionada.**

O índice clusterizado permanece estável quando a reserva muda. A busca pode ler toda a faixa, inclusive tarefas futuras,
e a recuperação percorre o índice clusterizado.
Isso reduz gravações no índice e pode aumentar o custo de leitura. Evite esse modelo para filas grandes e esparsas ou
IDs mal distribuídos.
A conclusão em lote usa `OPENJSON` com chaves, tokens e horários tipados. Use nível de compatibilidade 130 ou superior.
Trocar de estrutura exige migração do esquema. Mudar só a propriedade não cria os índices necessários.

## MySQL com recorrências frequentes

Em um novo banco InnoDB com MySQL 8.0.16 ou superior,
o [script striped](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-striped.sql)
cria a fila e o registro.
Migre as tabelas existentes antes de ativar `chronel.acquisition=mysql-striped` e `chronel.batch-completions=true`.
Use READ COMMITTED e conexão em UTC.

O servidor atribui e valida uma faixa estável a partir do ID.
Os gateways usam os dez bits menos significativos de [
`UUID_SHORT()`](https://dev.mysql.com/doc/refman/8.0/en/miscellaneous-functions.html#function_uuid-short) para alternar
a primeira faixa consultada entre sessões de um servidor.
A cada 32 turnos, a faixa inicial avança uma posição. Assim, dois grupos alternados podem visitar faixas pares e
ímpares, sem garantia de distribuição justa.
Se habilitar o log binário, use o formato por linha. Outras chamadas ou uma reinicialização do servidor podem mudar o
ponto inicial.

Cada worker atende as 32 faixas. Uma consulta bloqueia até 512 tarefas elegíveis de uma faixa com `SKIP LOCKED`. **A
ordenação por horário, prioridade e chave vale dentro dessa faixa.**
Mudanças de reserva preservam a chave primária. O script usa `ROW_FORMAT=REDUNDANT` para reservar espaço para campos de
posse de tamanho fixo que aceitam NULL.
Isso ocupa espaço em linhas ociosas. A busca pode ler toda a faixa e a recuperação pode ler a tabela inteira.
Prefira a estrutura padrão para filas grandes e esparsas, IDs mal distribuídos ou ordenação global.

Depois de uma busca vazia, a próxima consulta verifica se há trabalho vencido para o registro antes de percorrer as
faixas.
Um worker ocupado dispensa essa verificação até a primeira faixa vazia. Em geral, uma consulta ociosa custa um SELECT,
mas pode ler muitas linhas em filas esparsas.
A verificação mantém a leitura com bloqueio, o intervalo de consulta e o sinal após o commit local.

Dimensione a concorrência conforme o tempo de execução do handler e as conexões disponíveis.
Os [benchmarks](benchmarks.md) mostram os resultados do MySQL com e sem log binário.

## Muitas recorrências estáticas

Os instaladores striped originais calculam a faixa pelo ID. Assim, todas as chaves com ID `recurring`
ocupam uma única faixa. Para uma **fila nova** com muitas recorrências estáticas vencendo juntas,
compare a estrutura convencional com os instaladores alternativos de
[MySQL](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-static-striped.sql) e
[SQL Server](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-static-striped.sql).
Escolha um único instalador. Use o mesmo modo de aquisição striped do banco. A nova expressão combina nome e ID
para `recurring` e mantém a regra anterior para os demais IDs. A chave lógica permanece igual.

O worker atual usa a faixa da aquisição nas escritas e aceita as duas estruturas. **Workers antigos são
incompatíveis com os instaladores alternativos.** Os scripts não migram dados. Mantenha o esquema original
durante atualizações graduais ou se precisar voltar à versão anterior. Distribuir poucas linhas entre
muitas faixas diminui o lote por aquisição. Prefira a estrutura convencional para filas grandes e esparsas.

No SQL Server com aquisição combinada, uma página vazia com limite superior a um reduz a próxima consulta
a um token. Páginas parciais ajustam a estimativa para o dobro do resultado. Uma página cheia restaura o
limite normal. O primeiro lote após ociosidade pode exigir uma consulta adicional.

## Conclusões em lote no PostgreSQL, SQL Server e MySQL

Para handlers rápidos e idempotentes, teste `chronel.batch-completions=true` com `chronel.batch-size` acima de um.
O primeiro handler bem-sucedido espera até 2 ms pelos demais da mesma aquisição. Quem terminar depois pode formar outro
grupo.
As reservas continuam sendo renovadas até o fim da transação. Depois que o último participante processa
o resultado do commit ou do rollback, o worker devolve as vagas do lote juntas e sinaliza o poller uma vez.
Cada lote libera suas próprias vagas, mesmo que outro handler da mesma aquisição ainda esteja executando.
O polling não ganha uma espera adicional. Falhas de handler usam transações individuais.
O MySQL aceita agrupamento apenas com `mysql-striped`, via `JSON_TABLE`, com até 512 chaves e tokens por comando.
O H2 usa uma transação individual para cada conclusão.

Cada grupo bloqueia linhas em ordem de chave, verifica token e validade pela hora do servidor após o bloqueio, remove as
tarefas avulsas concluídas e reagenda as recorrentes.
Reservas vencidas ficam de fora. O worker confirma agendas personalizadas individualmente. Se uma regra
persistida for inválida ou não avançar, apenas essa reserva fica para recuperação após o vencimento.
Uma falha de persistência ainda pode reverter a conclusão **do grupo inteiro**.
Os handlers podem já ter produzido efeitos externos. A recuperação normal se aplica a essas linhas.
Mantenha o agrupamento desativado quando cada conclusão exigir transação independente.

No SQL Server, o gateway ordena as chaves ASCII antes de bloqueá-las e envia até 128 linhas por comando em `auto`, 256
em `sqlserver-output` ou `registry` e 512 em `sqlserver-striped`.
Todas as páginas do grupo compartilham a transação. O worker verifica reservas ativas duas vezes por intervalo de
heartbeat.
A renovação passa a ser possível após meio intervalo contado do início da aquisição. Assim, grupos recentes prestes a
terminar evitam renovações desnecessárias.
Cada varredura de recuperação pode confirmar várias páginas independentes. Use `chronel.batch-completions=false` para voltar às conclusões
individuais.

O script atual do PostgreSQL indexa os heartbeats apenas das linhas reservadas. Instalações com o índice completo
original continuam compatíveis.
Ativar o agrupamento dispensa migração nesse banco.
