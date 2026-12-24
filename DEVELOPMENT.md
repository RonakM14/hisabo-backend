# Hisabo development

Use the matching frontend branch dev/postgres-foundation beside this backend. Install JDK 25, Node 22.12+ and Docker Compose v2 with --wait. Run npm ci once in hisabo-frontend. Commands below run in hisabo-backend.

| Command | Data and access |
| --- | --- |
| node scripts/local.mjs | Start Postgres 17 and both apps. One isolated local development identity, no Google login. |
| node scripts/local.mjs google | Same stack with separate Google accounts. Open http://localhost:5173/overview. |
| node scripts/local.mjs db | Run only database setup, migrations and isolation checks. |
| node scripts/local.mjs stop | Stop Postgres and keep the volume. |
| npm run dev:all from the frontend directly | Existing local XML mode if no storage variables are set. |

Use Ctrl+C to stop the app before switching modes. Postgres binds to 127.0.0.1:5432. Keep the generated .hisabo-local-password private. The local migration owner provisions a separate restricted runtime login. Never publish the local API or Vite server. Local mode has no authorization boundary between people sharing a computer.

## Google
Create a Google OAuth web application client and configure your test users. Register this exact redirect URI.

    http://localhost:5173/api/login/oauth2/code/google

Put GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET in the backend .env (ignored by Git). Do not use VITE_ prefixes. Start with the google command. Stay on localhost during login so the session cookie survives the callback. Sign in, add a test transaction, sign out, verify a second account cannot see the transaction and reopen the first account. Sessions live on one backend instance and expire when it restarts.

## Downloading a ledger

Select the profile and year, then choose Download XML. The file contains financial information in clear text, including deleted transactions. Protect the downloaded copy. Hisabo blocks XML uploads. Existing local XML ledgers remain available in XML mode and are never uploaded automatically.

## Testing
Run ./mvnw test. To include PgLedgerTest and PgHttpTest use a disposable PostgreSQL database with both migrations applied and export HISABO_TEST_URL (JDBC), HISABO_TEST_USER and HISABO_TEST_PASSWORD for a restricted login inheriting hisabo_api. The tests create synthetic users. GoogleAccessTest uses placeholder credentials and checks redirects and access control without contacting Google.

## Production prerequisites
Run Flyway V1 and V2 once using an owner in a dedicated database. Set up a non-owner login with membership in hisabo_api and no superuser, creation or RLS bypass privileges. Do not give the login the migration password. Set SPRING_PROFILES_ACTIVE=prod, HISABO_JDBC_URL, HISABO_DB_USER, HISABO_DB_PASSWORD, GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET and HISABO_ORIGIN (HTTPS public origin without trailing slash). Use an authenticated encrypted database connection. Serve the frontend and /api on the same origin. Register the same callback path on that origin. Keep a single replica until sessions are shared.

The backend maps only verified issuer and subject to an owner. PostgreSQL locks that owner's row during each profile operation. Year edits replace the affected year's rows atomically. Profile metadata is staged in a private temporary directory per request and removed at request end. Load-test large exports and concurrent writes before launch. Verify Google callbacks, backups and restore, rate limits, privacy disclosures and the proposed Railway usage cutoff before exposing production. No deployment is included.
