# Chronel security

The host application must authorize each operation and protect database credentials.
Read the [security boundaries](docs/en/security.md) before integrating or upgrading Chronel.

## Before deployment

- Check [stored data and upgrade requirements](docs/en/security.md#stored-data-and-upgrades) against the payloads
  already in the queue.
- Verify [database permissions and schema changes](docs/en/database-migrations.md#verify-the-installation) with the
  application account.
- Follow the [production checklist](docs/en/production-guide.md) to test authorization, retries and recovery in staging.
