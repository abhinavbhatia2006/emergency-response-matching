# Release history

## 1.16.0

- Provide queue-based worker autoscaling and a sustained multi-replica load test.
- Roll back failed image updates with a guard against concurrent deployment changes.

## 1.15.0

- Require a writable PostgreSQL primary for readiness and return 503 on transient database outages.
- Verify application recovery across a writer restart and record query plans on a synthetic backlog.

## 1.14.0

- Give mail and browser delivery attempts unique ownership and expose aggregate queue health.
- Add audited, one-time retries for unexpired parked messages and limit new submissions across withdrawals.

## 1.13.0

- Give each priority a bounded queue window and preserve aging across priorities.
- Allow dispatchers to switch a reservation to alternative sources in one transaction.

## 1.12.0

- Offer separate Kubernetes web and worker pools with shared release images and independent scaling.
- Verify pending work survives a complete worker outage and resumes on recovery.

## 1.11.0

- Allow divisible requests to be submitted as separately tracked deliveries with explicit consent.
- Rank eligible sources using short-lived travel estimates verified by staff.

## 1.10.0

- Add session-bound Web Push, delivery retries and stale subscription cleanup.
- Escalate overdue urgent requests through monitoring.

## 1.9.0

- Add HTTP correlation, structured logs, tracing, capacity dashboards and service alerts.
- Test standby promotion and point-in-time recovery after a simulated writer failure.

## 1.8.0

- Require second-factor enrollment for production administrators and dispatchers.
- Publish an authenticated OpenAPI contract, enforce the API version and bound authentication work.

## 1.7.0

- Add supply cutoffs for time-sensitive pickups. Validate at review, reservation and dispatch.
- Separate stock planning from HTTP queries and batch reservation writes. Bound worker concurrency.

## 1.6.0

- Isolate metrics access, alert on stale database samples and keep scrapes independent of the writer.
- Rehearse upgrades with existing reservations and encrypted data. Verify concurrent duplicate submissions across replicas.

## 1.5.0

- Add private submission updates, session-bound live refresh and optional desktop alerts.
- Add verified recovery email and opt-in notifications with an encrypted, retryable delivery queue.

## 1.4.0

- Encrypt callback details, require a stable deployment key, add optional authenticator login and single-use recovery codes.
- Limit reset abuse and revoke other sessions when account protection changes.

## 1.3.0

- Support all-or-nothing reservations across up to four sources for divisible goods, with versioned dispatch and return.
- Add audited priority changes, per-provider pickup quantities and allocation reconciliation.

## 1.2.0

- Isolate failing reservations with savepoints, delayed retries and audited operator recovery.
- Add a demand report, queue alerts and a larger dual-replica load check.

## 1.1.0

- Added a single-host Oracle Cloud deployment for Arm with native PostGIS, automatic HTTPS, dedicated migration credentials and scheduled database backups.
- Added an Arm verification job for TLS, secure sign-in, database privileges, recovery and repeat deployment.

## 1.0.1

- Pinned supported GitHub Actions releases and added a disposable Kubernetes deployment test.
- Verified the autoscaler replica floor and replacement of a running pod.

## 1.0.0

- Standardized Sahara naming across the Java service, HTTP clients, database, containers and deployment artifacts. Upgrading a pre-1.0 Compose installation requires migrating the original database. Sign in again after upgrading.
- Replaced summary cards with a workload breakdown and direct links to urgent, waiting and stalled records. Added clearer mobile status explanations and confirmation screens.

- Added expiring, single-use account recovery and searchable account management.
- Added queue and review metrics, pinned container build inputs and a repeatable contention check.
- Added a Kubernetes deployment, release builds, environment configuration and recovery instructions.

## 0.4.0

- Added interactive coordinate picking, coverage and request radius maps.
- Added a review backlog count and a stale reservation indicator.
- Added a confirmed return path for failed deliveries and protected previously reviewed stock.

## 0.3.0

- Added separate requester and provider workspaces with self-registration and private tracking.
- Added a dispatcher review queue, callback details, withdrawal, stock adjustments and pickup tracking.
- Restricted community accounts to owned submissions, with role and concurrency tests.

## 0.2.0

- Added the responsive operator console, team administration and request history.
- Added a non-root container, local Compose installation and browser client tests.

## 0.1.0

- Added authenticated, role-scoped request and inventory APIs.
- Added durable matching, distance and capacity checks, reservations, dispatch, delivery and release.
- Added a PostgreSQL concurrency suite, HTTP permission tests and a continuous integration workflow.
