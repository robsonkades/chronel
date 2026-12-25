# Agende sua primeira fatura

[Documentação](README.md) · [English](../en/getting-started.md)

Execute a demo do Spring Boot com um banco H2 em memória. Você precisa do JDK 25, do PowerShell e de uma porta local livre. Os exemplos usam a porta 18080.

## 1. Compile e inicie a demo

Execute os comandos na raiz do repositório. Aguarde a mensagem `BUILD SUCCESS` antes de iniciar o Java.

```powershell
.\mvnw.cmd verify
$jar = '.\chronel-demo\target\chronel-demo-0.1.0-SNAPSHOT.jar'
java -jar $jar --server.address=127.0.0.1 --server.port=18080
```

No Linux ou macOS com PowerShell, use `./mvnw verify` e barras `/` no caminho do JAR.
A aplicação inicia com o perfil `pools`. Procure `thread=DEFAULT-` e `thread=SCHED-` no log.
Se a porta estiver ocupada, escolha outra no comando de inicialização e na URL do próximo passo.

## 2. Confira os agendamentos e adicione uma fatura

Abra um segundo terminal do PowerShell.

```powershell
$url = 'http://127.0.0.1:18080/jobs'
Invoke-RestMethod -Uri "$url/customers"
Invoke-RestMethod -Uri $url
```

A primeira chamada lista os agendamentos independentes dos clientes 123, 456 e 789.
A segunda devolve a chave da nova tarefa. Acompanhe o primeiro terminal para ver a execução da fatura cerca de 30 segundos depois.
Cada chamada a `GET /jobs` agenda outra fatura.

## 3. Encerre a demo

Pressione Ctrl+C no primeiro terminal. O H2 descarta a fila da demo ao encerrar.
O [teste de reinicialização](../../chronel-spring-boot-starter/src/test/java/io/github/robsonkades/chronel/scheduler/RestartTest.java) usa um arquivo temporário do H2 para verificar a persistência.

Em seguida, [experimente os perfis e pause um cliente](demo.md) ou [integre o Chronel à sua aplicação](installation.md).
