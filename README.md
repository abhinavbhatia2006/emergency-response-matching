# Sahara

[![Verify](https://github.com/abhinavbhatia2006/emergency-response-matching/actions/workflows/verify.yml/badge.svg?branch=main)](https://github.com/abhinavbhatia2006/emergency-response-matching/actions/workflows/verify.yml)

[API and matching rules](docs/api.md) · [Deployment and recovery](docs/operations.md) · [Oracle Cloud](docs/oracle.md) · [Release history](CHANGELOG.md)

Sahara helps a relief team match requests with verified local supplies. Requesters and providers have private workspaces. Dispatchers review submissions, reserve stock and confirm handoffs.

This service coordinates logistics. It does not contact emergency services or guarantee a response.

## Run locally

Install Docker with Compose v2 and Python 3.10 or later. Run the following command from this directory.

```sh
python scripts/setup.py
```

Open [Sahara](http://127.0.0.1:8080). Sign in as `admin` using the generated `ADMIN_PASSWORD` in the private `.env` file. Change it in the sidebar. The initial password only initializes a new database. Keep the database settings and SAHARA_DATA_KEY in a secure backup separate from the volume.

## Walk through a match

1. Use **Offer supplies** to create a provider account. Sign in, submit a listing and sign out.
2. Use **Request help** to create a requester account. Submit a smaller quantity of the same item near the supply.
3. Sign in as an administrator or dispatcher. Verify both submissions in **Review queue**. Only approve real, confirmed stock and requests.
4. Open **Requests** to inspect the reservation. Verify transport, access and recipients independently. Confirm dispatch when the goods leave and delivery when received.
5. Check **Activity** for the trail of actions. The requester can track progress and the provider can see active pickups. Open **Updates** in either workspace for the private activity feed. Use **Account security** to enroll an authenticator, save a recovery key or configure [optional email](docs/operations.md#notifications-and-upgrade-to-15).

Use `docker compose stop` and `docker compose start --wait` to stop and resume. Running the setup command again builds upgrades and applies database migrations.

## Stack

Java 25 and Spring Boot serve a React and TypeScript console. PostgreSQL 17 with PostGIS stores the queue, sessions, inventory and audit history. Multiple application instances can share the same database.

## Mapping

Use **Pick on map** in a submission or enter latitude and longitude directly. The staff coverage map shows active requests in orange and available listings in green. Pan or zoom to narrow the area, filter by item and select a pin or its record in the side list. Zoom in when a result limit is displayed. A circle on a request represents the match radius. Distances are straight-line estimates. Check road access and travel time separately.

The application defaults to a coordinate grid. Local Compose enables an optional street layer. Turning it on shares the viewed area and browser connection information with OpenStreetMap. Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright). Follow the [tile service policy](https://operations.osmfoundation.org/policies/tiles/). For a production installation, set `MAP_TILES=LOCAL` and route same-origin `/tiles/{z}/{x}/{y}.png` requests to an approved OSM-derived tile service, or use `GRID` to keep all mapping local.

Released under the [MIT license](LICENSE).

## Development and testing

Use Java 25, the included Maven wrapper, Node.js 22.20 or later and Docker. Build the console before packaging the Java service. The integration suite resets test tables in a dedicated database named `sahara_test`. Never point it at a shared database.

```sh
docker run --name sahara-tests --rm -d -p 127.0.0.1:54987:5432 -e POSTGRES_USER=sahara -e POSTGRES_DB=sahara_test -e POSTGRES_PASSWORD=local-validation-only postgis/postgis:17-3.5
cd web
npm ci
npm test
npm run build
cd ..
./mvnw clean verify
docker stop sahara-tests
```

On Windows use `.\mvnw.cmd clean verify`. If PostgreSQL is still initializing, wait until `docker exec sahara-tests pg_isready -h 127.0.0.1 -U sahara -d sahara_test` succeeds. The server embeds the console from `web/dist`. For UI development, use `npm run dev` in `web` with the API running on localhost port 8080.

End-to-end tests require Chrome and a disposable Compose installation with its initial credentials. They create synthetic accounts, stock, requests and activity. In `e2e` run `npm ci` then `node --env-file=../.env --test workflow.test.mjs`. The [CI workflow](.github/workflows/verify.yml) also runs concurrent HTTP traffic through two application instances, restarts the stack and checks database invariants. The [load harness](scripts/load.py) only targets loopback.

## Release process

Open one pull request per release branch. Require the integration, browser and load, Kubernetes, and Arm deployment jobs before merging. Keep the Maven version, Kubernetes image tag and Oracle installation command in sync. The release includes combined, [separate web and worker](docs/operations.md#separate-web-and-worker-pools) and [queue-scaled](docs/operations.md#queue-based-autoscaling) deployments. In a disposable cluster, CI stops all workers, verifies queued work resumes on restart, raises the web autoscaler minimum from three to four pods and checks pod replacement. It also verifies automatic rollback after a failed worker image update. Validate CPU-driven scaling separately with production metrics and representative load.

Tag the merged commit with its semantic version. The tag workflow packages the tested container archive, runnable JAR, deployment template and SHA-256 checksums as GitHub Actions artifacts. Promote those artifacts through staging and production using the [operations guide](docs/operations.md).
