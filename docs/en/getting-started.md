# Schedule your first invoice

[Documentation](README.md) · [Português (Brasil)](../pt-BR/getting-started.md)

Run the Spring Boot demo against an in-memory H2 database. You need JDK 25, PowerShell and a free local port. The
examples use port 18080.

## 1. Build and start the demo

Run these commands from the repository root. Wait for `BUILD SUCCESS` before starting Java.

```powershell
.\mvnw.cmd verify
$jar = '.\chronel-demo\target\chronel-demo-0.1.0-SNAPSHOT.jar'
java -jar $jar --server.address=127.0.0.1 --server.port=18080
```

On Linux or macOS with PowerShell, use `./mvnw verify` and forward slashes in the JAR path.
The `pools` profile starts by default. Look for `thread=DEFAULT-` and `thread=SCHED-` in the log.
If the port is busy, choose another port in both the launch command and the URL below.

## 2. Check the schedules and add an invoice

Open a second PowerShell terminal.

```powershell
$url = 'http://127.0.0.1:18080/jobs'
Invoke-RestMethod -Uri "$url/customers"
Invoke-RestMethod -Uri $url
```

The first request lists independent schedules for customers 123, 456 and 789.
The second returns a new task key. Watch the first terminal for an invoice about 30 seconds later.
Every request to `GET /jobs` schedules another invoice.

## 3. Stop the demo

Press Ctrl+C in the first terminal. H2 discards the demo queue at shutdown.
The [restart test](../../chronel-spring-boot-starter/src/test/java/io/github/robsonkades/chronel/scheduler/RestartTest.java)
uses a temporary H2 file to exercise persistence.

Next, [try other profiles and pause a customer](demo.md) or [add Chronel to your application](installation.md).
