# Instale e atualize o esquema da fila

[Documentação](README.md) · [English](../en/database-migrations.md)

A fila deve existir antes do primeiro envio ou da inicialização do worker. A aplicação é responsável pelo esquema.
Escolha **um único método** de instalação por ambiente. Se usar Flyway ou Liquibase, retire o mesmo script da
inicialização SQL do Spring.

## Escolha a estrutura da fila

Use o SQL da versão do starter que será implantada. Comece pelo script padrão, a menos que tenha escolhido
um [modo de aquisição](databases.md) específico. Aplique apenas uma estrutura por fila.

| Banco      | Estrutura padrão                                                                                                                            | Estrutura striped                                                                                                                                                                 |
|------------|---------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| H2         | [schema-h2.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-h2.sql)                 | Indisponível                                                                                                                                                                      |
| PostgreSQL | [schema-postgresql.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-postgresql.sql) | Indisponível                                                                                                                                                                      |
| MySQL      | [schema-mysql.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql.sql)           | [schema-mysql-striped.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-mysql-striped.sql) com `mysql-striped`             |
| SQL Server | [schema-sqlserver.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver.sql)   | [schema-sqlserver-striped.sql](../../chronel-spring-boot-starter/src/main/resources/io/github/robsonkades/chronel/scheduler/schema-sqlserver-striped.sql) com `sqlserver-striped` |

Para uma fila padrão com `registry`, execute o [comando de sessão](databases.md#registro-indexado-opcional)
imediatamente antes do instalador na **mesma conexão**. Em uma migração versionada, inclua esse comando no arquivo SQL.
Feche a conexão ou limpe a configuração de sessão ao terminar. Os scripts striped já criam o registro.

## Aplique manualmente

1. Confira o banco e o esquema padrão com a conta de implantação. Faça backup da fila existente antes de alterar o
   esquema.
2. Execute o script inteiro em um cliente do banco. Preserve o bloco procedural do PostgreSQL, as variáveis de sessão e
   os comandos preparados do MySQL ou os blocos condicionais do SQL Server. Evite dividir o arquivo a cada ponto e
   vírgula.
3. Execute as verificações abaixo com a conta da aplicação. Registre a versão do script aplicado.

Em uma aplicação descartável com H2 e inicialização SQL do Spring,
a [configuração da demo](../../chronel-demo/src/main/resources/application.properties) seleciona o recurso do starter.

```properties
spring.sql.init.schema-locations=classpath:io/github/robsonkades/chronel/scheduler/schema-h2.sql
```

## Use o Flyway

O exemplo pressupõe um H2 vazio com o Flyway configurado e o caminho padrão de migrações no classpath. A migração foi
testada com Flyway Core 11.14.1 e H2 2.5.252.

1. Copie `schema-h2.sql` para `src/main/resources/db/migration/V1__chronel_queue.sql` na aplicação. Se já houver
   migrações, escolha a próxima versão livre.
2. Execute a operação `migrate` do Flyway no banco de destino e depois `validate`. Confira se `flyway_schema_history`
   registrou sucesso.
3. Execute `migrate` novamente sem alterar o arquivo. Nenhuma migração nova deve ser aplicada. Para mudanças futuras,
   siga
   as [regras de versionamento do Flyway](https://documentation.red-gate.com/flyway/flyway-concepts/migrations/versioned-migrations).

Se a aplicação atender vários bancos, separe as migrações por banco e selecione o diretório correspondente em cada
implantação. Carregue apenas o script adequado e inclua o módulo do Flyway exigido pelo seu ambiente.

## Use o Liquibase

Em um H2 vazio, coloque `schema-h2.sql` ao lado de `src/main/resources/db/changelog/chronel.yaml`. Use esse YAML como
changelog principal ou inclua-o uma única vez no changelog existente. O changeset foi testado com Liquibase Core 4.23.2
e H2 2.5.252.

```yaml
databaseChangeLog:
  - changeSet:
      id: chronel-h2-001
      author: app
      dbms: h2
      changes:
        - sqlFile:
            path: schema-h2.sql
            relativeToChangelogFile: true
            splitStatements: true
            stripComments: true
```

Execute `update` e confira se existe uma entrada `chronel-h2-001` em `DATABASECHANGELOG`. Uma segunda execução deve
preservar a contagem. Essa [configuração de sqlFile](https://docs.liquibase.com/change-types/sql-file.html) é específica
do H2. Para outro banco, use outro changeset, o SQL correspondente e uma estratégia de delimitadores testada com o
cliente e o banco escolhidos. O filtro `dbms: h2` ignora esse changeset em outros bancos.

## Verifique a instalação

Esta consulta de leitura deve executar sem erros e retornar zero linhas, mesmo em uma fila com dados.

```sql
SELECT task_name, task_id, recurrence, execution_time, picked, paused
FROM chronel_task WHERE 1 = 0;
```

Com registro ou modo striped, execute também `SELECT registry_id, task_name FROM chronel_registry WHERE 1 = 0;`. Confira
os índices previstos no script. No SQL Server striped, verifique `chronel_lane` e a permissão para usar `chronel_turn`.
Em homologação, envie uma tarefa de teste e confirme o efeito e a remoção da linha após o sucesso. A consulta vazia,
sozinha, não verifica a escrita.

## Atualize ou recupere a fila

Compare o esquema instalado com o script de destino e teste a diferença em uma cópia restaurada. Os instaladores podem
adicionar a coluna `recurrence` ausente. Reaplicá-los não converte uma fila padrão em striped nem corrige todas as
diferenças de índices. Crie uma migração versionada para cada atualização e preserve as já aplicadas.

Para uma mudança incompatível, pare os produtores, aguarde o fim dos handlers ativos, pare os workers e faça um backup
consistente. Preserve chaves, payloads, agendas e pausas. Compare contagens e valide as permissões antes de liberar o
tráfego. Em caso de falha, mantenha a fila parada e aplique uma correção testada ou restaure versões compatíveis da
aplicação e do banco em conjunto. Confira os efeitos externos antes de reprocessar tarefas. Apagar a fila destrói as
pendências.

Continue com a [lista de verificação para produção](production-guide.md).
