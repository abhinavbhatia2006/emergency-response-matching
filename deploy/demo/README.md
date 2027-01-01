# Present Sahara with a Cloudflare Quick Tunnel

Run these commands in the repository root with Python 3.10+ and Docker
Compose v2 or later. Use Docker Desktop with Linux containers on x86-64.
The first start needs the internet to retrieve images and dependencies.

```sh
python deploy/demo/demo.py start
```

Wait for the HTTPS URL. Anyone with the link can reach sign-in and create
community accounts. Only use fictional data. Share the URL privately and
stop the tunnel when finished. No host ports are published. The tunnel can
reach the app. PostgreSQL is isolated on a separate internal network.

1. Before presenting, open the URL and sign in as `admin`. The one-time
   setup password is in `deploy/demo/private/initial-admin`. Keep it off
   screen. Set up an authenticator and save the backup code privately.
   Change the password under Account security. The file does not reflect
   later password changes.
2. Register a fictional supply of four blankets. Create an urgent request
   for four blankets within the matching radius. Open the reservation,
   confirm dispatch, check Coverage map, confirm delivery and open Reports.
3. To show community intake, use separate browser profiles for Request help
   and Offer supplies. Staff approve submissions in Review queue.

| Command after `python deploy/demo/demo.py` | Effect |
| --- | --- |
| `status` | Print the currently registered URL. Check the page before sharing. |
| `restart-tunnel` | Replace only the tunnel container and print a new URL. No application build. |
| `backup` | Save a logical dump in the ignored private directory while the database is running. |
| `stop` | Remove the demo containers and networks. Keep images, database volume and private files. |
| `start` | Reuse a running tunnel or build from the current checkout with Docker's cache, migrate and launch. |

Stop and start to deploy code changes. Keep `deploy/demo/private/settings`
with the database. It includes the data key. A fresh installation uses its
own passwords, database volume and accounts, independent of normal local
development. Subsequent starts back up the database before migration.
Keep backups protected and manage disk usage. No scheduled jobs are installed.
A new hostname requires signing in again.

[Quick Tunnels](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/do-more-with-tunnels/trycloudflare/)
are temporary and depend on the host staying online. They do not support
server-sent events, so the inbox polls every five seconds on these hosts.
External mail and web push require separate provider configuration.
Use this setup for demonstrations only. CI uses a loopback TLS proxy and
a throwaway database to verify access restrictions, enrollment, reservations,
backup recovery and repeat deployment without creating a public URL.
