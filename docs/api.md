# Sahara HTTP API

The service and console share an origin. Paths below follow `/api`. Send JSON for writes, include `X-Sahara: 1` on every non-GET request, and retain the HttpOnly session cookie. Use HTTPS. No endpoint accepts a caller-supplied actor identity for an operational change.

The current major version is 1. Send `Sahara-API-Version: 1` or omit it for existing clients. Unsupported versions receive 406 before writes. Signed-in staff can download the OpenAPI document from GET /api/openapi. The business rules in this guide also apply.

## Access

| Account | Allowed operations |
| --- | --- |
| Requester | Create, view and withdraw own submissions. Cancel an owned request before dispatch. |
| Provider | Submit supplies, manage verified stock within the approved total, see active pickup references and quantities. |
| Observer | Read operational requests, inventory, activity, map and counts. No submission contact details or writes. |
| Dispatcher | Observer capabilities plus submission review, callback lookup, intake, inventory and handoff actions. |
| Administrator | Dispatcher capabilities plus account management, recovery code issuance and metrics. |

A production administrator or dispatcher who has not enrolled an authenticator receives enrollmentRequired=true on sign-in. This session can manage its password, read its own session and protection status, sign out and enroll. Operational access requires successful enrollment. Disabling the authenticator returns that account to enrollment.

## Accounts

| Method and path | Request or result |
| --- | --- |
| POST /register | `login`, `password`, `role`. Public roles are REQUESTER and PROVIDER. |
| POST /session | `login`, `password` and `code` if two-step sign-in is enabled. Returns login, role and enabled flag. Sets a 12-hour session cookie. |
| GET /session | Signed-in account. |
| DELETE /session | Revokes this session. |
| POST /password | `current` and `password`. Ends all sessions for the user. |
| POST /recover | `login`, `code`, `password`. Consumes the one-time code and ends all sessions. |
| GET /team?prefix= | First 101 matching usernames and roles. Narrow the prefix for larger sets. |
| POST /team | `login`, `password`, `role`. Can provision staff. |
| POST /team/{login} | Boolean `enabled`. Suspension invalidates sessions and recovery codes and pauses active provider listings. Existing commitments still need staff review. |
| POST /team/{login}/recovery | Issue a replacement 15-minute code to a different enabled user. Returns `code` once. Verify identity first and transmit privately. |

Usernames start with a lowercase letter and contain 3–40 lowercase letters, digits, dots, underscores or hyphens. Passwords are 14–64 characters and at most 72 UTF-8 bytes. Session and recovery tokens are stored as digests. Passwords are hashed with bcrypt. Use a saved recovery key, a verified recovery email when configured, or an administrator-issued code. Password resets preserve active authenticator requirements.

## Intake and review

Use an independent UUID in the `Idempotency-Key` header on each new request, offer or community submission. Retry the same payload and key after a timeout. Reusing a key with different data returns 409. Direct intake keys persist for at least 48 hours. Community submission keys remain associated with that submission.

A request body looks like this.

```json
{
  "label": "Meals for the community centre",
  "location": {"site": "North gate", "lat": 21.152, "lon": 79.085},
  "item": "MEAL",
  "quantity": 24,
  "radiusKm": 15,
  "priority": "HIGH"
}
```

An offer has its own total. Optionally include expiresAt as an ISO 8601 instant with an offset. The server checks the pickup deadline at intake, review, reservation and dispatch. Expiration prevents new handoffs. Staff can release an existing reservation or complete a delivery already in transit. Offer a new lot to extend availability.

```json
{
  "label": "Transit kitchen",
  "location": {"site": "Loading bay", "lat": 21.144, "lon": 79.083},
  "item": "MEAL",
  "total": 60
}
```

Locations use WGS84 decimal degrees. Items are WATER_LITRE, MEAL, HYGIENE_KIT, FIRST_AID_KIT, BLANKET, BED_NIGHT, PASSENGER_SEAT and POWER_BANK. Each is a discrete unit. Bed nights and passenger seats are consumed once, so submit new capacity for a subsequent trip or night. The system does not schedule future time slots. Quantities range from 1 to 10,000 per request and 1 to 1,000,000 per supply. The request radius is 1–250 km. Priorities are NORMAL, HIGH and URGENT.

| Method and path | Behavior |
| --- | --- |
| POST /mine/requests or /mine/supplies | Wrap the corresponding example in `{"body": ..., "contact": "..."}`. Returns the submission ID. Limit of 20 pending per account. |
| GET /mine | Owned submissions, review notes, current status and version. |
| POST /mine/{submissionId}/withdraw | Withdraw while pending. |
| POST /mine/requests/{requestId}/cancel | `version` and `reason`. Waiting and reserved only. |
| GET /mine/supplies/pickups | Active pickup references for owned supplies. No request location or contact. |
| POST /mine/supplies/{supplyId} | `version`, `total`, `active`. Total includes delivered and reserved units. |
| GET /review | Pending reviews, oldest first. |
| POST /review/{submissionId} | Boolean `approve` and required `note` visible to the submitter. Approval creates a single operational record. |
| GET /review/contact | Specify one query parameter, `request` or `supply`, to retrieve the linked submission. |
| POST /requests or /supplies | Staff intake uses the example directly. It bypasses community review. |

The personal and review lists return up to 26 records. Show 25 and use the last displayed ID as `before` for personal history or `after` for the review queue. For pickups use the last displayed `pickupId` as `before`. Discard the lookahead row.

## Operations

| Method and path | Parameters or behavior |
| --- | --- |
| GET /requests | Filters `state`, `item`, `priority`, `window` (OVERDUE, STALE, TODAY). |
| GET /supplies | Filters `item`, `available=true`. |
| GET /requests/{id} or /supplies/{id} | Current record with version. |
| POST /requests/{id} | `version`, `action`, optional `reason` up to 240 characters. See transitions below. |
| POST /supplies/{id} | `version`, `total`, `active`. Pausing prevents new matches. |
| GET /events | Filters `request`, `supply`. Historical actions, actor, timestamp, detail and references. |
| GET /summary | Current workload, overdue, stale, pending review and UTC day delivery counts. |
| GET /maps | Selected base layer. |
| GET /coverage | `west`, `east`, `south`, `north`, optional `item`. Up to 151 recent open requests and 151 available supplies within the extent. Split date-line-crossing queries into two extents. |

Request, supply and event lists are newest first. Use `limit` (1–200, default 50) and `before` (exclusive ID). Read responses return 200. For a 400 correct the input, for a 401 sign in again, for a 403 check permissions, for a 404 check the reference and for a 409 read the latest version before taking any action. Rate-limited requests return 429. Retry transient failures with jitter, and verify the current record before retrying any transition.

## State and matching

```mermaid
stateDiagram-v2
    [*] --> WAITING
    WAITING --> RESERVED: eligible stock
    WAITING --> CANCELLED: CANCEL
    RESERVED --> CANCELLED: CANCEL
    RESERVED --> WAITING: RELEASE
    RESERVED --> DISPATCHED: DISPATCH
    DISPATCHED --> DELIVERED: DELIVER
    DISPATCHED --> WAITING: RETURN
```

The matcher looks at up to 48 due jobs per priority ordered by due time and ID. Within this window, URGENT receives a 30-minute ordering advantage and HIGH receives 10 minutes. Older work can overtake newer priority requests. Workers skip locked rows. This is bounded priority scheduling, without a global ordering guarantee across simultaneous workers.

PostGIS filters by item, active stock, sufficient uncommitted capacity, exclusions and spherical radius. With no current travel estimates, the nearest eligible unlocked source wins with the supply ID as tie breaker. When no single unlocked source can cover the order, workers try the four largest eligible lots in descending available quantity, then by verified travel time when available, distance and ID. They take only the quantities needed to complete the order. Seats and bed nights always require one source. A request never holds partial stock. The distance is a spherical estimate, not a route. Verify access, timing and transport separately. A worker commits the reservation, request state, audit event and queue removal together. A rollback leaves work available for another worker. Missing stock defers work for approximately 3 seconds, doubling to 120 seconds with jitter. New stock wakes up to 128 nearby eligible jobs.

SWAP is a dispatcher override for a RESERVED request. Confirm no goods have left and provide a reason. It excludes every current source and seeks a complete alternative immediately, ahead of queued work. It increments the version once. If no full plan can be locked, a 409 leaves the old reservation and history intact. Use RELEASE to rejoin the queue without a replacement.

CANCEL, RELEASE and RETURN require reasons. RELEASE and RETURN exclude that source from subsequent matches for that request. RETURN is only for confirmed receipt of all usable goods back at the source. A lost or partially returned shipment requires manual reconciliation by the dispatch lead. Keep the original reservation until reconciled. Delivery permanently consumes the units. The overview flags waiting requests after 15 minutes and unconfirmed reservations after 30 minutes. The worker never releases goods solely on a timer.

## Operations reports

Staff can read `GET /api/operations/demand?days=7` for 1–90 UTC calendar days inclusive of today. Rows group currently known outcomes by intake date and item. Waiting, delivered and cancelled are request counts. Units sum all original requested quantities, including cancelled demand.

`GET /api/operations/blocked` lists up to 100 oldest parked matches. Dispatchers and administrators can return one to the queue with `POST /api/operations/blocked/{id}/retry` and the usual write header. A duplicate retry returns 409.

## Coordinated pickups

Use `GET /api/requests/{id}/allocations?version=N` for the full pickup plan. A stale request version returns 409. The legacy supplyId and distanceM identify the first planned source only. For provider pickup pagination use the last visible pickupId as the exclusive before cursor. Each provider sees only its own lots.

Dispatch requires every reserved source to be active. Dispatch, delivery, release and return operate on the whole order. Release and verified return exclude all assigned lots for that request. Do not use these transitions for a partial physical handoff. Escalate discrepancies to the dispatch lead.

Dispatchers and administrators can POST to `/api/requests/{id}/priority` with version, priority and a required reason (at most 200 characters) while waiting. A change wakes ordinary deferred work and preserves the original intake time for aging.

## Account security

All signed-in users can read GET /api/account/protection. POST /api/account/authenticator with password starts a ten-minute enrollment and returns the Base32 secret once. POST /api/account/authenticator/confirm with code returns a single-use backup. POST /api/session accepts an additional code field for enrolled users. Use a fresh six-digit authenticator code for each sign-in. POST /api/account/authenticator/disable requires password and code. A sign-in with a single-use backup permits replacement using the same session and password for ten minutes. Changing enrollment revokes other sessions.

POST /api/account/reset-key with password replaces the saved self-service reset key. Use it once as the code on /api/recover. Password changes, recovery and suspension invalidate saved reset keys.

## Private updates and email

GET /api/account/updates returns the last 25 notifications for the current login. Each contains id, submissionId, action and createdAt. GET /api/account/stream uses server-sent events. On each refresh message fetch the current snapshot using the session cookie. A stream contains no user or submission data. Reconnect on timeout and refresh the snapshot periodically when disconnected.

GET /api/mail reports whether the installation supports SMTP. POST /api/forgot with login returns 202 for any syntactically valid username, subject to throttling. A verified account with no live recovery code receives a 15-minute code for POST /api/recover. An outstanding code stays valid until used, replaced by an administrator, invalidated by an account change or expired.

GET /api/account/email returns available, verified, pending and alerts. Use the usual write header on the following POST endpoints.

| Path | Body fields | Effect |
| --- | --- | --- |
| /api/account/email | email, password | Start verification. The current address remains valid until replacement. |
| /api/account/email/confirm | code | Verify once within 15 minutes. Disable alerts until explicitly enabled. |
| /api/account/email/alerts | alerts (boolean) | Enable or disable generic status emails for the verified address. |
| /api/account/email/remove | password | Remove the address, outstanding recovery code and queued messages. |

### Background notifications

GET /api/account/push returns the installation public key (null when disabled) and whether this session has a registered device. After a user gesture and browser permission, subscribe through the /alerts.js service worker with this applicationServerKey. POST /api/account/push with the subscription endpoint to replace this session's device. DELETE /api/account/push removes it. Browser notifications carry no case information. Fetch the authenticated inbox for details.

## Independent deliveries

A requester can opt into two to four independently reviewed deliveries of divisible items. POST /api/mine/requests/deliveries?count=3 accepts the same body and creation key as /mine/requests and returns a list of receipts. The title is limited to 74 characters to allow a delivery number. One transaction creates the complete set, subject to the usual pending limit. Reuse the original key on a retry. The server distributes units evenly, putting extra units in the earliest deliveries. Every delivery is visible and can be withdrawn, reviewed, allocated, cancelled and tracked separately. Counts in reports treat these as separate requests. Seats and beds require a single request.

## Travel estimates

Staff may add a routes array to direct intake or a request approval. Each entry has supplyId and minutes. Accept up to eight distinct active, in-radius supplies of the same item, with a travel estimate between one and 1440 minutes. These values must be verified independently by dispatch. Requester forms cannot specify routes. Staff estimates appear in the internal audit trail. There is no remote traffic service.

For 30 minutes, eligible whole sources with an estimate rank before unverified routes, ordered by ascending minutes, distance and ID. In a combined pickup, capacity remains the first sorting criterion. Expired travel estimates have no effect. Always confirm route conditions before dispatch.

## Delivery operations

Staff can read `GET /api/operations/deliveries` for aggregate ready, parked and retryable counts for MAIL and PUSH. These counts exclude expired messages and contain no recipient data. A parked job can also appear in the retryable count.

An administrator can POST `{"reason":"Provider restored"}` to `/api/team/deliveries/MAIL/retry` or `/api/team/deliveries/PUSH/retry`. Supply a nonblank reason of at most 160 characters. The response is the number of jobs restarted, from 0 to 50. Each call selects a new batch. Refresh status before sending another call. A job retains its original expiry and can be restarted once. This operation does not confirm external delivery.

Transient database unavailability can return HTTP 503 with `Retry-After: 3`. Respect the delay and use bounded backoff with jitter. For a create operation reuse the same idempotency key and payload. Check the latest version or audit history before repeating any other write. An interrupted response leaves the outcome uncertain.
