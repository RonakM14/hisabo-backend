# Hisabo local development
Keep both checkouts side by side. Install Docker Compose v2 (with --wait), JDK 25 and Node 22.12+. Run npm ci in hisabo-frontend once. From hisabo-backend run:

    node scripts/local.mjs

This prepares Postgres, migrates with Flyway, checks isolation with synthetic data and launches the existing frontend dev:all script. Open http://hisabo.localhost:5173. Ctrl+C stops the application. The database persists across restarts. To manage only the database:

    node scripts/local.mjs db
    node scripts/local.mjs stop

Use the local Docker context. Port 5432 must be free. Database hisabo_local, host 127.0.0.1, local administrator hisabo_owner. Keep .hisabo-local-password private and retain it with the Docker volume. Do not remove the volume to troubleshoot startup errors. Windows users should use WSL if file permissions are a concern.

## Storage boundary
The current Java app still reads and writes XML. No real data is copied into the database. The existing frontend command npm run dev:all still works without Docker. Apply new schema changes in subsequent Flyway versions. Use a dedicated empty cluster because V1 creates a cluster-wide role. The local administrator is for migration and testing only.

Before enabling SQL in the application, provision a restricted login inheriting hisabo_api. Resolve the owner UUID from a verified Google identity server-side and bind it with SELECT set_config('hisabo.actor', ?, true) inside each transaction. Verify connection reuse after rollback. Implement explicit XML import and download, reconcile refunds, deleted records, budgets and exports, and preserve the originals. Mortgage and merchant storage are separate follow-up work.

## Production gate
Only local and prod profiles are planned. The Dockerfile builds a preview image using disposable XML storage. The prod profile intentionally keeps the server on loopback. Do not publish the current unauthenticated XML service. Before exposing Railway, require authentication, private PostgreSQL, tested restore, migration credentials separate from runtime, request quotas and privacy review. Set the proposed $15 usage alert and $30 compute cutoff before accepting traffic. Confirm backup and external service costs separately. No Railway resources are created by these commands.
