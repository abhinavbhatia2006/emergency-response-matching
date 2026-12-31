# Operating Sahara

## Installation choices

The loopback Compose stack is for a workstation or acceptance testing. It binds only 127.0.0.1, uses plain HTTP and connects as the local database owner. Keep it off the public Internet. Production requires a dedicated PostgreSQL database, a protected network, a registry, an HTTPS ingress and an operational team.

The application serves the production frontend and API on port 8080. It requires no sticky sessions, shared filesystem or separate message broker. Every replica can run the worker. PostgreSQL remains the consistency boundary and the primary availability dependency.

| Setting | Meaning |
| --- | --- |
| DATABASE_URL | JDBC URL. For production, use the writer endpoint and verify the server identity with `sslmode=verify-full` and a mounted CA certificate. |
| DATABASE_USER, DATABASE_PASSWORD | Runtime PostgreSQL credentials. Local username defaults to `sahara`. |
| ADMIN_PASSWORD | Initial `admin` password on an empty database. Use a random 32-character value. Rotate it at first login. Omit it after provisioning. |
| SAHARA_DATA_KEY | Required 32-byte random secret encoded as 64 hex characters. Supply the same key to all replicas. |
| SAHARA_METRICS_TOKEN | Optional random bearer credential for a private metrics collector. Use 32 random bytes encoded as hex. |
| SECURE_COOKIES | Defaults to true. Compose overrides this for loopback. |
| MAP_TILES | GRID, LOCAL or OSM. The cluster default GRID sends no tile traffic. LOCAL expects same-origin OSM-derived tiles. |
| POOL_SIZE | Maximum application connections per process. Defaults to 16, set to 10 on web pods and 6 on dedicated workers. |
| MATCHING_ENABLED | Defaults to true. Disable on API-only replicas or when rehearsing a restore. |
| DELIVERY_ENABLED | Defaults to true. Disable on API-only replicas to leave email and push delivery to workers. |
| WORKER_ONLY | Defaults to false. When true, only GET requests to liveness, readiness and authenticated Prometheus metrics can pass the worker filter. |
| MATCHING_BATCH, MATCHING_DELAY_MS | Maximum transactions per worker cycle and delay between cycles. Defaults to 48 and 350. Use positive integers. |
| APP_PORT | Host port used by Compose. Defaults to 8080. |
| SPRING_FLYWAY_ENABLED | Defaults to true. Set to false only when migrations have run separately. |

## Production rollout

1. Provision a PostgreSQL 17 writer with PostGIS and btree_gist. Use a dedicated database and install both extensions in public as its administrator. Configure encrypted backups, point-in-time recovery, replica promotion and monitoring with your provider. Allow connections only from deployment and application networks.
2. Have a migration role own the application schema. On an empty database run the versioned SQL in `src/main/resources/db/migration` with Flyway using that owner. Use Flyway's schema history for upgrades. The application can also migrate at startup with `SPRING_FLYWAY_USER`, `SPRING_FLYWAY_PASSWORD` and `SPRING_FLYWAY_URL`. Prefer an isolated migration job so the service cannot change schema. Set `SPRING_FLYWAY_ENABLED=false` on runtime pods after the separate migration. Never edit applied migrations.
3. Grant the runtime role CONNECT, schema USAGE, SELECT on application tables, sequence USAGE and SELECT, and application DML. Limit events to INSERT and SELECT. Keep the runtime role out of administrator and replication roles. Apply the grants after every schema upgrade. Use [the grant example](../deploy/grants.sql) with an existing role named sahara_app.
4. From the checked tag, build `docker build -t "$IMAGE" .` and push the image to your registry. Alternatively download the image archive from that tag's successful Verify workflow. Check `sha256sum -c sahara.tar.gz.sha256` and run `docker load -i sahara.tar.gz`. Retag and push it. Record the immutable registry digest.
5. Create a namespace and use a secret manager to provision a Secret named `sahara-config` with the configured variable names above. Use a separate high-entropy initial administrator password. For a private registry, provide an image pull secret. Mount the PostgreSQL CA and set `sslrootcert` in the JDBC URL when required. Set up CPU metrics for the autoscaler.
6. Set the registry and digest in a deployment copy of `deploy/kubernetes/base/kustomization.yaml`. Replace `newName` and replace `newTag` with `digest: sha256:...`. The checked-in image domain deliberately cannot resolve. Check the selected Kubernetes context before applying changes.

```sh
kubectl -n sahara apply --dry-run=server -k deploy/kubernetes
kubectl -n sahara apply -k deploy/kubernetes
kubectl -n sahara rollout status deployment/sahara --timeout=6m
kubectl -n sahara get pods,hpa,pdb
```

7. Connect the ClusterIP service to the site's TLS gateway. Adapt [the ingress example](../deploy/ingress.example.yaml) with your ingress class, verified hostname and TLS Secret. Redirect HTTP to HTTPS, restrict origins, discard untrusted forwarded headers, accept requests only through the gateway, and exclude `/actuator` from public routes. Configure the private tile service before using LOCAL. Limit request bodies to 16 KiB, including chunked bodies, and rate limit account creation, login, reset, and submission by source. Keep request bodies, cookies and map query strings out of access logs. Configure network policy for approved ingress, DNS and database connections only.
8. Before opening traffic, rotate the initial administrator credential, create a second administrator for recovery and test a synthetic request through dispatch. Verify operator staffing, escalation contacts, retention policy, backup recovery, real traffic budgets and the response process for outages. Place privileged access behind additional identity controls when required. Enroll privileged accounts with an authenticator. Identity proofing is an operator responsibility.

## Capacity and monitoring

The supplied HPA targets 65% CPU with three to twelve pods. With one surge pod, budget at least 130 application connections plus room for administration, migrations and database maintenance. Size this against the actual server. Avoid scaling beyond the writer's connection, I/O and lock budgets. The disruption budget requires two ready pods during voluntary disruptions. Spread across failure domains and validate that the cluster has capacity for a surge. Do not count on the autoscaler during database saturation.

- `GET /actuator/health/liveness` measures process liveness. Readiness at `/actuator/health/readiness` also checks the database.
- Keep `GET /actuator/prometheus` private. Administrators can inspect it with a session. For a collector set SAHARA_METRICS_TOKEN through the runtime secret and use Prometheus authorization type Bearer with credentials_file pointing to a read-only secret mount. Scrape each instance over an authenticated private network with TLS. No API route accepts that token. Rotate it in the collector and service together. Omitting it disables bearer access.
- Sample queue and mail counts every 30 seconds. If the database becomes unavailable the endpoint can still serve the last sample. Watch `sahara_telemetry_timestamp_seconds` and treat stale counts as unknown.
- Monitor HTTP errors, latency histograms, JVM memory, Hikari wait times, `sahara_match_total` by result, `sahara_queue_ready`, `sahara_queue_lag_seconds`, and `sahara_review_pending`. Aggregate queue gauges using max across replicas. Sum worker counter rates. A deferred attempt means no eligible unlocked stock was available, which can be normal.
- Investigate growing ready lag, repeated worker errors and unavailable pods. Separate insufficient inventory from an unhealthy queue. Review urgent requests and stale reservations with the dispatch lead. Alert thresholds must reflect the team's response targets.

## Backup and recovery drill

Back up the database before each release. Use the same or a compatible PostgreSQL client and an isolated, empty restore target with the same extensions. Protect the dump as sensitive data. For local Compose with synthetic data, the following commands keep the dump in the database container during the drill.

```sh
docker compose exec -T db pg_dump -U sahara -d sahara -Fc -f /tmp/sahara.dump
docker compose exec -T db createdb -U sahara restore_check
docker compose exec -T db pg_restore -U sahara -d restore_check --no-owner --exit-on-error /tmp/sahara.dump
docker compose exec -T db psql -v ON_ERROR_STOP=1 -U sahara -d restore_check < deploy/checks.sql
```

Use a new database name for subsequent drills. All consistency queries should return zero rows. Container-local files are temporary. Store real backups on separate encrypted storage. For recovery, stop intake and matching, restore to a new writer, revoke all restored sessions and recovery codes, and reconcile post-backup physical handoffs with dispatch staff before re-enabling traffic. Confirm recent migrations and inventory totals. Record the actual recovery time and lost data interval.

### Upgrading a pre-1.0 workstation

The 1.0 Compose project uses a new volume, PostgreSQL role and database name. Stop the old application first. Back up the original database with its original user and verify that the dump is readable. Keep the original volume intact. Start only the new database with `docker compose up -d db --wait`. The image already initializes PostGIS. Install btree_gist as the new database owner, copy the dump to the new database container, and restore the application schema with `pg_restore --schema=public --no-owner --no-acl --single-transaction -U sahara -d sahara`. Excluding the other schemas avoids conflicts with extension-owned objects. Verify record counts and run the setup command to migrate and start the application. Check the application and run the consistency queries before retiring the original volume. Clients must sign in again and use the new write header.

## Rollback

Pause intake if correctness is in doubt. Inspect rollout events and the current Flyway version. For a compatible schema, roll back with `kubectl -n sahara rollout undo deployment/sahara`, then check rollout status, readiness and a read-only inventory sample. Otherwise keep the service isolated and deploy a forward fix or restore to a separate writer with explicit reconciliation. Older binaries may lack authorization rules for newer roles. Never expose a pre-community release against a database containing community accounts.

## Data handling

All accounts share a single relief operation. Use a separate deployment and database for another organization. Callback details and coordinates are stored in PostgreSQL. Protect disks, backups, logs and the approved tile service. Operational and audit history is retained until an operator applies an approved retention process. Sessions expire after 12 hours, recovery codes after 15 minutes, and creation keys after at least 48 hours. Review local obligations and implement an approved redaction schedule before collecting real data.

## Matching incidents

Load [the Prometheus rules](../deploy/alerts.yaml) in a private monitoring system. Route critical alerts to the on-call dispatcher and database operator. Test routing with a synthetic failure before opening intake. A missing scrape needs investigation even when the last queue size was zero.

1. For a growing ready queue, verify the writer and worker health, connection wait times and locks. If the database is saturated, slow intake and recover the writer before increasing workers. Keep a manual dispatch log during an outage.
2. A reservation integrity error rolls back to a savepoint. The worker retries after approximately 5, 10, 20 and 40 seconds. The fifth consecutive integrity failure parks that request. Ordinary stock shortages retry indefinitely. Connection failures interrupt the batch without parking records.
3. Open Reports and inspect the request and audit trail. Confirm stock with the providers. Resolve any migration or inventory discrepancies and run the [consistency checks](../deploy/checks.sql). Retry once, verify the result and record the incident. A retry never confirms a physical handoff. Cancel the request with a reason if it was handled manually.
4. During the version 1.2 upgrade stop older matching workers before migration. Older binaries do not understand parked requests.

## Upgrade to 1.3

Pause writes and stop all older processes before V6. Take a verified backup. Migration backfills a pickup for every existing reservation, dispatch and delivery. Reapply grants, then run checks.sql before enabling workers. Verify every client uses the allocations endpoint before dispatching split orders. After the first split assignment, older binaries cannot safely operate on the data. Use a forward fix or reconcile physical movements during an isolated restore.

## Account protection and upgrade to 1.4

Use the setup script for local installations or the server installer for Oracle. Both persist a new data key alongside the database settings on first use. For Kubernetes generate one with `openssl rand -hex 32` in a private terminal. Store it in the sahara-config Secret and make an independent encrypted backup. Losing this key makes encrypted data unreadable. Restarted services verify the key against the database. Never replace it in place. Rotation requires a controlled re-encryption migration.

Stop earlier binaries before V7. Back up the database and settings, run migrations, refresh grants and deploy. New callback contacts and authenticator seeds are encrypted at the application boundary with AES-256-GCM. Old contacts are converted in batches. Verify `SELECT count(*) FROM submissions WHERE NOT protected_contact` reaches zero. Existing dumps, logs and old database pages may still contain plaintext. Restrict access and enforce retention. Other fields including labels and coordinates remain readable to the database. Do not put contact information into public descriptions or audit notes.

Enroll an authenticator from Account security and save the one-time backup code privately. A password recovery key replaces the password only. It never removes an active second factor. After using a backup to sign in without the device, use the same session and password within ten minutes to disable the lost factor and enroll a replacement. Maintain a second administrator. Keep node clocks synchronized. Do not log request bodies, cookie values, codes or keys.

## Notifications and upgrade to 1.5

Stop old writers, apply V9 and refresh grants before enabling traffic. Keep the existing data key. Inbox inserts and mail intents commit with the corresponding review, reservation or transition. A rollback discards them together. Existing audit entries are not replayed. The inbox shows the latest 25 entries. A periodic cleanup prunes entries older than 30 days in batches.

Allow unbuffered text/event-stream responses through the gateway. Keep idle timeouts above 30 seconds. Each instance accepts up to 2,000 streams and five per session. A batched query checks attached sessions and inbox versions every two seconds. The browser refreshes on reconnect and polls periodically. Desktop alerts require browser permission, a secure context and an open tab. Treat them as a convenience. Verify the current record before acting. Monitor sahara_stream_connections alongside socket, memory and database budgets.

### Optional mail delivery

Leave SAHARA_SMTP_HOST empty to disable outbound mail. For authenticated SMTP, supply SAHARA_SMTP_HOST, SAHARA_SMTP_PORT (default 587), SAHARA_SMTP_USER, SAHARA_SMTP_PASSWORD and SAHARA_MAIL_FROM through the runtime secret. For the single server use deploy/oracle/private/settings. For local testing use the ignored .env. Allow egress only to the approved SMTP endpoint. STARTTLS and server identity validation are required. Confirm the sender domain and sending quota with the provider. Test delivery using an operator-controlled inbox before enabling user access. External delivery and provider pricing depend on that service.

The queue stores encrypted codes, and verified addresses are encrypted separately. Status emails contain no case details. Verification and reset jobs expire after 15 minutes, updates after one day. Delivery uses two concurrent slots per replica and two-minute leases. A crash after SMTP acceptance can produce a duplicate. An in-flight message may still arrive after opting out. SMTP acceptance does not establish inbox delivery.

Review sahara_mail_delivery_total by result, sahara_mail_ready and sahara_mail_parked. Failed deliveries retry after 10, 20, 40 and 80 seconds. After five failures the item stops. Check the provider, credentials, certificate chain and egress before using the administrator retry control in Reports.

Leave mail disabled during restore drills. Before resuming a restored writer, purge stale mail jobs, pending verification challenges, restored sessions, password recovery codes and reset keys. Review second-factor enrollment, previously consumed backups and password changes since the snapshot. Reconcile account suspensions before restoring public access.

## Matching capacity and upgrade to 1.7

Stop older writers before V10 so they cannot reserve expired inventory. Apply the migration and recheck runtime grants. Existing offers have no deadline. A deadline does not free reserved stock. Dispatchers must confirm the goods are still at the pickup point before releasing a reservation.

Each replica defaults to one matching worker. MATCHING_WORKERS allows up to half the connection pool. Each slot runs at most MATCHING_BATCH transactions per cycle and skips new cycles while occupied. Watch sahara_match_busy_total with queue age. The worker skips locked inventory, so adding workers can increase retries when requests concentrate on a single lot. Compare lag and database saturation under representative contention before changing concurrency.

### Separate web and worker pools

For independent scaling, use the isolated profile in place of the commands in step 6. Both profiles share the same versioned image, database and Secret.

```sh
kubectl -n sahara apply --dry-run=server -k deploy/isolated
kubectl -n sahara apply -k deploy/isolated
kubectl -n sahara rollout status deployment/sahara-worker --timeout=6m
kubectl -n sahara rollout status deployment/sahara --timeout=6m
kubectl -n sahara get pods,hpa,pdb
```

The Service and HPA select only web pods. Two worker pods handle matching and outbound notifications. Each runs two matching slots and has six database connections. With one surge pod per Deployment, plan for 130 web connections and 18 worker connections, plus administration and maintenance capacity. Allow additional headroom for terminating pods. Keep workers off ingress. Permit private probe and metrics traffic and restrict worker egress to necessary destinations, including configured notification providers.

Set the worker replica count in `deploy/isolated/worker/role.yaml` based on sustained queue lag, pool waits and writer capacity. The worker disruption budget requires one available pod. Watch the queue during rollout. While all workers are offline, users can submit requests but matching and notifications will wait. Restore the workers and verify that eligible jobs drain and inventory balances reconcile. When switching back, roll out the combined profile and confirm processing before retiring the separate worker Deployment and its disruption budget. Applying the combined profile alone leaves those objects running.

## Privileged access and upgrade to 1.8

Enable secure cookies on every public instance. With SECURE_COOKIES=true (the default), administrators and dispatchers must enroll an authenticator. The insecure workstation profile is for loopback tests only. Before upgrading, enroll two administrators separately and store their backup codes offline. Perform initial enrollment privately, before exposing the gateway. Limit access to staff account provisioning. An attacker who acquires an initial password before the operator could enroll a different device. Verify the operator independently and issue fresh credentials if enrollment is in doubt.

AUTH_CONCURRENCY defaults to eight in-flight password, recovery and account operations per replica. Excess requests receive 503 with Retry-After. Tune against CPU capacity and preserve the edge rate limits. Confirm the dashboard and team endpoints return 403 to a new unenrolled privileged account. Deployment verification on Arm exercises this sequence over HTTPS.

## Service indicators and incident response

Import [the dashboard](../deploy/dashboard.json) into Grafana and choose a Prometheus source dedicated to this installation. With shared monitoring, scope the rules and panels to the correct job and deployment. Collect HTTP duration histograms and scrape each pod over a restricted management network. Example initial objectives over a rolling 30 days are 99.9% non-5xx API responses and p95 below 750 ms. Exclude long-lived event streams. These measures cover observed traffic. Use independent HTTPS probes for complete outages and failures before requests reach the server. Calibrate the objectives using representative workloads. Measure review delay and physical response separately.

The summary endpoint combines concurrent reads and caches aggregate counts for one second per replica. Inventory decisions, user sessions and record versions always read PostgreSQL. Measure demand before adding partitioning. Profile the ready-window, spatial and daily demand queries on a staging copy with EXPLAIN (ANALYZE, BUFFERS) and monitor statement latency, table growth and vacuum lag.

Logs use structured ECS JSON. Use X-Trace-Id to correlate slow responses and server failures. Treat inbound trace headers as untrusted. Strip them at external ingress unless the upstream is trusted. HTTP observation omits raw URLs. Use TRACE_EXPORT=true only after configuring TRACE_ENDPOINT with a private OTLP HTTP endpoint ending in /v1/traces. Set TRACE_SAMPLE_RATE between zero and one. The default is 0.05. Metrics and log export over OTLP stay disabled. Check the collector for private fields and apply retention rules before enabling production exports.

## Database recovery

CI runs [a physical recovery drill](../scripts/recovery-test.sh) in a disposable PostGIS container. It copies the synthetic application data, verifies a physical base backup, establishes replication, waits for confirmed replay, stops the test writer, promotes its standby and checks that it accepts writes. A separate cluster replays archived WAL only through a named recovery point. Inventory checks run on both copies. Never run this drill against a live service. Its temporary clusters use private local sockets and are discarded with the container.

For production use an independent failure domain, protected WAL archive, monitored replication and a provider-managed writer endpoint. Define acceptable data loss and recovery times with the operator. During failover isolate the old writer, suspend all workers, check replay lag and require operator sign-off before promoting. Repoint the writer endpoint and recycle pooled connections. Verify a single writable primary, run checks.sql and reconcile post-failure handoffs before reopening intake. For a logical incident, recover to a separate writer at the selected point, apply the account and notification cleanup above and only then cut over. The drill does not configure automatic failover or continuous archiving for the single-server profile.

## Background updates and upgrade to 1.10

Apply V11 and refresh grants. Leave PUSH_CONTACT empty to disable outbound Web Push. To opt in, set it to a monitored mailto address on all instances. Keep the data key and push_identity row together across deployments. Allow outbound HTTPS only to approved browser services. Supported hosts are fcm.googleapis.com, updates.push.services.mozilla.com and web.push.apple.com. The server rejects redirects and unsupported endpoint formats. Subscription capabilities are encrypted in PostgreSQL. Never log request bodies or provider URLs.

The browser needs HTTPS, a supported push service and permission from the user. The service worker displays a generic reminder and stores no case data. The provider sees delivery metadata and the configured operator contact. Enabling notifications registers this browser until the session ends. Revocation removes queued sends. A notification already accepted can arrive up to five minutes later. Verify the feature on the intended browsers using a test account.

Monitor sahara_push_delivery_total by result. Accepted indicates provider acceptance only. A gone or missing subscription is retired. Other failures retry up to five attempts. Jobs expire after an hour. Check provider availability and re-enroll when necessary. Critical overdue urgent requests use the separate SaharaUrgentWaiting alert. Route it to staffed dispatch and test escalation separately. Browser and email delivery are best effort.

## Upgrade to 1.11

Stop older writers, back up and apply V12, then refresh grants. Check review permissions and run a synthetic split request before enabling intake. A requester must consent to separate deliveries. Each gets a separate operational reference and may reach a different outcome. Do not record an incomplete physical handoff as delivered. For travel estimates, confirm that dispatchers can independently verify the route before entering it.

## Upgrade to 1.13

Back up the writer. Apply V13 in a maintenance window sized for the active queue. It backfills the priority on every pending job and builds the index for the three matching lanes. Reapply grants and run `deploy/checks.sql`. The database keeps priorities synchronized for inserts and changes from both application versions. A code rollback to 1.12 can retain the migration. Confirm dispatchers understand the difference between switching suppliers atomically and releasing stock to rejoin the queue. Never switch sources after collection.

## Upgrade to 1.14 and notification recovery

Drain and stop older delivery processes before applying V14. Reapply grants and upgrade every delivery worker before retrying any messages. Each worker claims a job with a new lease ID. A late response cannot acknowledge another attempt. External services can still receive duplicate sends if a process fails after submission. If rolling back code, stop delivery first and reconcile active leases before restarting.

Reports shows unexpired email and push jobs that are due, stopped or eligible for another attempt. Verify provider health and consent before retrying. Administrators can restart up to 50 stopped jobs per channel, earliest deadline first. Record an operational reason without addresses, tokens or case details. Each job can be restarted only once, for up to five more attempts within its original lifetime. Monitor `sahara_push_parked`, `sahara_mail_parked` and delivery counters by result, including stale and worker_error. Investigate persistent failures with the operator. Let old codes expire. Never reset counters by hand.

Each account can submit 30 new community records per minute, including individual deliveries and withdrawn records. The 20 pending review limit still applies. Exact retries of committed records do not consume this allowance. Keep source-level limits and body size controls at the gateway.

## Writer availability and query plans

Readiness requires a writable connection outside recovery. Liveness stays independent of PostgreSQL. Configure the provider's stable writer endpoint or list the primary and standby addresses in the JDBC URL, for example `jdbc:postgresql://db-a:5432,db-b:5432/sahara?sslmode=verify-full`. Match the trusted certificate names on every host. The runtime configures primary selection, three-second connect and host recheck intervals, TCP keepalive and a 15-second socket read timeout. Avoid URL properties that override primary selection. Set equivalent connection options on any separate migration client. Check the [driver connection settings](https://jdbc.postgresql.org/documentation/use/) when tuning timeouts.

A provider or a separate cluster manager must fence the old writer and promote a standby. Sahara reconnects when a writable host becomes available. It never promotes a database itself. Confirm the failed node cannot take writes and verify database consistency. CI stops the disposable writer and checks liveness, readiness, a session request and recovery with the same application process. The physical promotion drill is separate. Test the real provider and measure recovery time before admitting public traffic.

CI runs `scripts/query-profile.sql` only against an isolated sahara_test database. It explains representative priority selection, geographic filtering and demand aggregation after adding 50,000 requests and 20,000 lots. Data rolls back and sequences advance. Compare execution time, row estimates and buffer reads with staging data before changing indexes or introducing read replicas. Keep session, review and reservation reads on the writer.

## Queue-based autoscaling

Use the optional elastic profile for a dedicated installation with a private metrics pipeline. Keep the combined or fixed worker profile when the external metrics API is unavailable. Use one installation per namespace and a single cluster per Prometheus data source. Each scrape needs namespace, job and instance labels.

1. Scrape every pod at least every 30 seconds and install [the alert and recording rules](../deploy/alerts.yaml). The recording rule takes the maximum fresh due count within each namespace. Multiple replicas observe the same queue. Missing or stale observations must stay absent. Watch telemetry age and alert on a missing scaling signal.
2. Merge [the external rule](../deploy/adapter.example.yaml) into an existing [Prometheus Adapter](https://github.com/kubernetes-sigs/prometheus-adapter/blob/master/docs/externalmetrics.md) installation. Restrict access to external metrics. Confirm that `kubectl get --raw /apis/external.metrics.k8s.io/v1beta1/namespaces/sahara/sahara_pending_matches` returns one current value for this installation.
3. Follow production rollout steps 1 through 5. Set the registry digest as in step 6 and substitute `deploy/elastic` for `deploy/kubernetes` in both apply commands. Verify both deployments and both HPAs. When switching from fixed worker replicas, preserve the minimum worker count during the handover.
4. In staging, submit representative batches and watch the worker HPA, matching lag, pool waits, retries and writer load together. The initial target is 96 due jobs per worker pod with a floor of two and ceiling of eight. Scale up by at most two pods per minute and down by one after five minutes of stability. Tune on measured throughput. Deferred jobs waiting for inventory, quarantined requests and notification queues do not drive this metric.
5. At maximum with one surge per group, budget 130 web and 54 worker connections plus headroom for terminating pods and database operations. Reduce the ceiling before applying on smaller writers. To return to fixed workers, establish a safe worker count, retire the worker HPA and apply the isolated profile. Confirm that queue lag returns to normal.

CI validates the manifests with the Kubernetes API, forces independent HPA minimums, and exercises the recording rule with duplicate, stale and cross-namespace observations. The local test cluster has no external metrics provider. Verify end-to-end metric retrieval and autoscaling against the target provider.

## Rolling out an image

Use the image-only rollout helper for a healthy existing deployment after checking backward compatibility of the database, workers and API. Run one change at a time with a trusted kubeconfig and permission to get, watch and patch the named Deployment. Keep secret values in Secret references. Record and retain the current image digest. The helper requires an explicit context, namespace, workload and immutable replacement image.

```sh
python3 scripts/rollout.py --context "$CONTEXT" --namespace sahara --deployment sahara-worker --image "$IMAGE"
python3 scripts/rollout.py --context "$CONTEXT" --namespace sahara --deployment sahara --image "$IMAGE"
```

In the combined profile only update sahara. The configured rolling strategy keeps all available pods and adds at most one surge pod per deployment. Observe the worker update and verify a synthetic match before updating the web tier. Stop if either command fails. Exit 0 means rollout completed, 2 means the candidate failed and the previous image rolled out again, and 1 means an operator must inspect state. A concurrent change to the deployment identity or pod template prevents automatic reversal. An image rollback does not undo migrations, roll back the other group, resolve a network partition or detect a functional regression that passes readiness. Verify version, error rates and queue age after every change. For incompatible upgrades use a maintenance window.

## Sustained load verification

On a disposable Compose stack only, start a second replica as in the acceptance job. Export its generated admin password privately. Use `python3 scripts/soak.py --disposable --port 8080 --peer 18083 --seconds 300`. Each wave authenticates, retries one offer concurrently, submits demand for twice the available stock, then reads every request on the second instance. Synthetic waiting requests accumulate between waves. Review per-wave submission latency, fill time and growth in queue lag. Run deploy/checks.sql before disposing of the database. Increase the duration and vary inventory, geographic density and traffic on a representative staging environment before defining capacity commitments.
