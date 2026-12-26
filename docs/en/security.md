# Security boundaries

[Documentation](README.md) · [Português (Brasil)](../pt-BR/security.md)

Use the scheduler inside a trusted application. Authorize each operation
against the caller and the specific resource before calling Chronel. A
`TaskKey` identifies a row. Anyone able to submit work to the database
can supply input to a registered handler. Restrict database writes to
trusted producers and workers. Separate mutually untrusted applications
into different database security domains. The registry selects handlers
and does not enforce tenant access.

`pause` and `resume` return `false` for names absent from the local registry.
A controller that previously managed another application's tasks must
delegate those operations to an authorized application with those definitions.

## Stored data and upgrades

- Use minimal, concrete DTOs. Chronel serializes the declared input type with
  a private copy of the host Jackson configuration. It disables global
  default typing and rejects class-name type IDs. A root input annotated with
  `@JsonTypeInfo` using `CLASS` or `MINIMAL_CLASS` fails registration at
  application startup. Use explicitly registered logical names for polymorphic DTOs. Review custom serializers,
  deserializers,
  mix-ins and type resolvers as application code. Fields limited to a
  runtime subclass can be omitted when using a base type.
- Submit a single JSON value with unique object keys. Chronel rejects duplicate
  keys during serialization, before inserting the task. For existing rows,
  duplicate keys, invalid JSON or null input fail before invoking a typed
  handler. The worker applies the regular failure policy.
  Review existing rows before rollout, especially class-tagged
  JSON and rows larger than the configured limit. Use matching versions
  and limits on producers and workers.
- The limit is checked after serialization and before deserialization.
  JDBC may already have materialized the text. Limit incoming requests at
  the application boundary. The database column can impose a smaller
  limit, including `VARCHAR(65535)` in the provided H2 schema.
- Cron accepts up to 4,096 UTF-16 code units including spaces and 128 items
  per field. The stored recurrence including its prefix and zone accepts
  up to 4,608 units. Migrate longer rules before upgrading. An invalid rule
  can prevent completion and lead to repeated attempts.
- Keep definition and scheduler names free of identifying information.
  Chronel's worker logs report the definition and exception class without
  exception messages or stack traces. Application logging, JDBC tracing
  and custom metrics require their own redaction. Store references instead
  of secrets in job data. The schema stores the payload as text.
