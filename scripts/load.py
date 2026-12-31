"""Exercise an isolated loopback deployment. Creates durable synthetic rows."""
import argparse
import concurrent.futures
import http.client
import json
import os
import secrets
import statistics
import threading
import time
import uuid

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--port", type=int, default=18082)
parser.add_argument("--peer", type=int, help="Also send traffic to a second local replica")
parser.add_argument("--count", type=int, default=100)
parser.add_argument("--clients", type=int, default=8)
parser.add_argument("--disposable", action="store_true", required=True)
args = parser.parse_args()
if not 2 <= args.count <= 5000 or not 1 <= args.clients <= 64:
    parser.error("Use 2–5000 requests and 1–64 clients")

client = threading.local()
cookie = ""

def call(path, payload=None, peer=False, key=None):
    if not hasattr(client, "connections"):
        client.connections = {}
    port = args.peer if args.peer and peer else args.port
    if port not in client.connections:
        client.connections[port] = http.client.HTTPConnection("127.0.0.1", port, timeout=30)
    conn = client.connections[port]
    headers = {"X-Sahara": "1", "Cookie": cookie, "Content-Type": "application/json",
               "Idempotency-Key": key or str(uuid.uuid4())}
    conn.request("GET" if payload is None else "POST", "/api/"+path,
                        None if payload is None else json.dumps(payload), headers)
    response = conn.getresponse()
    data = response.read()
    if response.status != 200:
        raise RuntimeError(f"{path} returned {response.status}")
    return json.loads(data) if data else None, response.getheader("Set-Cookie")

_, session = call("session", {"login":"admin","password":os.environ["ADMIN_PASSWORD"]})
cookie = session.split(";")[0]
if args.peer:
    for attempt in range(60):
        try:
            if call("session",peer=True)[0]["login"] != "admin":
                raise RuntimeError("Session mismatch")
            break
        except (OSError, http.client.HTTPException):
            client.connections.pop(args.peer,None)
            if attempt==59:
                raise
            time.sleep(1)
# The coordinator is idle while the submission pool runs. Do not reuse
# its login sockets after the server keep-alive deadline.
for conn in client.connections.values():
    conn.close()
client.connections.clear()

position = {"site":"Test point","lat":-(10+secrets.randbelow(50000)/1000),
            "lon":-(10+secrets.randbelow(120000)/1000)}
base = {"label":"Concurrency check","item":"HYGIENE_KIT","location":position}
capacity = args.count//2
# Concurrent retries may land at different replicas before the first commit is visible.
supply_key = str(uuid.uuid4())
def offer(i):
    return call("supplies", {**base, "total": capacity}, peer=bool(i%2), key=supply_key)[0]

with concurrent.futures.ThreadPoolExecutor(max_workers=args.clients) as pool:
    offers = list(pool.map(offer, range(args.clients)))
if len({row["id"] for row in offers}) != 1:
    raise RuntimeError("Concurrent retries created duplicate stock")
supply = offers[0]

def send(i):
    start = time.monotonic()
    data, _ = call("requests", {**base,"quantity":1,"radiusKm":1,
                              "priority":["NORMAL","HIGH","URGENT"][i%3]},peer=bool(i%2))
    return data["id"], (time.monotonic()-start)*1000

start = time.monotonic()
with concurrent.futures.ThreadPoolExecutor(max_workers=args.clients) as pool:
    entries = list(pool.map(send,range(args.count)))
ingested = time.monotonic()
while True:
    current, _ = call("supplies/"+str(supply["id"]))
    if current["reserved"] == capacity:
        break
    if current["reserved"] > capacity or time.monotonic()-start > 120:
        raise RuntimeError("Reservation invariant or time budget exceeded")
    time.sleep(.3)

filled = time.monotonic()
def read(entry):
    return call("requests/"+str(entry[0]),peer=True)[0]

with concurrent.futures.ThreadPoolExecutor(max_workers=args.clients) as pool:
    jobs = list(pool.map(read,entries))
if len({j["id"] for j in jobs}) != args.count or sum(j["supplyId"]==supply["id"] for j in jobs)!=capacity:
    raise RuntimeError("Missing or duplicate assignments")
if sum(j["state"]=="WAITING" for j in jobs)!=args.count-capacity:
    raise RuntimeError("Unexpected overflow assignment")

latencies = statistics.quantiles([e[1] for e in entries],n=100,method="inclusive")
print(json.dumps({"submitted":len(entries),"clients":args.clients,"stock_attempts":len(offers),"stock_rows":1,"reserved":capacity,
                  "waiting":args.count-capacity,"submit_per_second":round(args.count/(ingested-start),1),
                  "p50_submit_ms":round(latencies[49],1),"p95_submit_ms":round(latencies[94],1),
                  "p99_submit_ms":round(latencies[98],1),"fill_seconds":round(filled-start,2)}))
