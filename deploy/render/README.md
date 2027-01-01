# Sahara on Render and Neon

This deployment uses one Free Docker web service and one dedicated Neon Free
PostgreSQL 17 project in Singapore. Use synthetic data only. Keep the workspace
on Hobby without a payment method and check usage before demonstrations.
[Render Free](https://render.com/docs/free) sleeps after 15 minutes without
inbound traffic. Matching, expiry checks and delivery workers pause with it.
[Neon Free](https://neon.com/pricing) has finite compute, storage and transfer.
Either service can suspend access. This is unsuitable for live emergencies.

## Initial install

1. Create an empty Neon project with the default `neondb` database. Use the
   smallest compute size (0.25 CU) and leave automatic suspension enabled.
2. Run `python deploy/render/bootstrap.py` from the repository root. Execute
   its SQL in one transaction as the owner in Neon's SQL editor. Save the
   single password result privately. Never put the result in logs or Git.
   The script installs the numbered SQL migrations, including PostGIS and
   btree_gist, then applies `deploy/grants.sql`. It fails if the role exists.
3. Use the repository's `render.yaml` on branch `deploy/free-hosting` for a
   **new** installation. If a service already exists, use its dashboard
   instead of provisioning another one. Supply these values in Environment.

| Variable | Value |
| --- | --- |
| NEON_HOST | Direct write endpoint hostname only, without protocol, port or credentials |
| DATABASE_PASSWORD | Password returned for sahara_app, never the owner password |
| SAHARA_DATA_KEY | 32 cryptographically random bytes encoded as 64 hex digits |
| ADMIN_PASSWORD | Unique initial password of 14 to 64 ASCII characters |

Back up the data key securely. Losing it makes protected records unreadable.
Sign in as `admin`, enroll an authenticator, change the password in Account
security and save a recovery key privately. Remove ADMIN_PASSWORD after the
first login. Changing the environment variable cannot reset an existing login.

## Operations

- Deploy manually from the selected branch. The render profile disables Flyway
  at runtime. This initial install does not populate Flyway history. Record
  the deployed commit and highest migration (currently V14). Before upgrading,
  back up Neon and apply only new SQL files as owner in numeric order, followed
  by the current grants. Never rerun bootstrap or point an automatic migrator
  at this schema.
- The public GET /healthz checks application readiness without querying Neon.
  Check GET /api/mail and an authenticated workflow for database connectivity.
  Management endpoints are private. The app uses five direct TLS connections
  at most and runs its workers inside the web process. No external scheduler,
  persistent disk, paid worker or database add-on is needed.
- The map uses OpenStreetMap for interactive viewing. Follow the
  [tile policy](https://operations.osmfoundation.org/policies/tiles/).
  Browser push needs a public operator contact in PUSH_CONTACT (mailto URI).
  Email requires SAHARA_MAIL_FROM, SAHARA_SMTP_HOST, SAHARA_SMTP_PORT and
  provider credentials in SAHARA_SMTP_USER and SAHARA_SMTP_PASSWORD.
  Use an approved STARTTLS provider on an allowed port such as 2525.
  Render Free blocks outbound ports 25, 465 and 587. In-app updates and
  recovery keys work independently of those integrations.

## Rehearsal

Open the site a few minutes before presenting. Sign in and open Overview.
Register four blankets at a fictional depot. Create an urgent request for four
blankets nearby, within the matching radius. Show the reservation, confirm
dispatch, locate the request on Coverage map, then confirm delivery and
review Reports. Use a unique label for each run. Have the local installation
available if a provider is unavailable.
