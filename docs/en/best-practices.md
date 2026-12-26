# Design reliable tasks

[Documentation](README.md) · [Português (Brasil)](../pt-BR/best-practices.md)

Use this checklist when reviewing a handler that changes business data or calls another system.

## Define the business operation

- Give each handler a stable name such as `invoice.send.v1`. Names and IDs are case-sensitive and accept 1–128 ASCII
  letters, digits or characters from `_.:-`. For an incompatible payload change, introduce a new definition and keep the
  previous one until its queue drains.
- Use a small, concrete DTO with a durable business identifier. Store references to sensitive data. Keep producers and
  consumers on compatible [JSON contracts and limits](security.md).
- Register the same definition on producers that submit or control its tasks. Submit after discovery, for example from
  an `ApplicationRunner`. If two definitions accept the same class, pass the registered `Task.OneTime<T>` explicitly.

## Commit the intent with the business change

When an order must always produce a task, save the order and call `scheduler.schedule(...)` inside the same Spring
transaction using the same data source and transaction manager. Test a forced rollback and check that neither write
persists. The handler runs later, outside this transaction.

A custom ID can prevent two live rows with the same key. A duplicate insert can roll back the caller's transaction.
Successful one-time completion deletes the row, so the key can be used again. Keep permanent deduplication in the
business domain.

## Make retries safe

Consider an invoice sent successfully just before a worker loses its lease. Another worker may run the same operation
again.

1. Derive a stable operation ID from the invoice and billing period. A recurring task reuses its `TaskKey` across
   periods, so its key alone would suppress future invoices.
2. For a database-only effect, enforce a unique operation ID and apply the business change in the same transaction. For
   an external provider, reuse its idempotency key when supported. Reconcile uncertain outcomes before resending.
3. Return only after the work finishes. Propagate failures that should trigger retries. A detached asynchronous call can
   fail after Chronel has already recorded success.
4. Simulate a failure after the effect and before confirmation in a test environment. Verify one business effect across
   repeated attempts.

## Control retries and shutdown

Bound network calls and database waits. The lease can be renewed while a handler runs, so `chronel.lease-duration` does
not cap handler runtime. A pause prevents new acquisitions while a claimed attempt can still finish. Authorize control
operations against the current resource.

See [execution and shutdown](execution.md) for exhausted attempts and [recipes](recipes.md) for code examples.
