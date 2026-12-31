# Sahara on Oracle Cloud

Use a dedicated, unupgraded [Free Tier account](https://www.oracle.com/cloud/free/) for a small public demonstration with synthetic data. A single host runs the full client, API, workers, PostgreSQL 17 with PostGIS and the Caddy HTTPS gateway. This configuration has no standby server or managed failover. Keep the [operational requirements](operations.md) for a staffed service. Never rely on the demo to reach emergency responders.

## Stay inside the free allowance

1. Pick the home region during registration. Check the [current Always Free limits](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) and existing consumption before provisioning. Decline paid upgrades, including when capacity is unavailable. Trial credits expire.
2. In Compute, create one Always Free eligible VM.Standard.A1.Flex instance in that region. Use 2 OCPUs, 12 GB of memory, the standard Canonical Ubuntu 24.04 Arm platform image and a default 50 GB boot disk. A 31-day month consumes 1,488 OCPU hours and 8,928 GB hours. Leave additional volumes, paid images, paid management options and paid backup policies off. Stop if eligibility is unclear or there is a charge.
3. Attach a public subnet with an internet gateway, a default route to it and a public IPv4 address. Restrict TCP 22 to the administrator's current public IPv4 address with a /32 prefix. Remove any broader SSH rule in the subnet security list as well. Allow TCP 80 and 443 from 0.0.0.0/0. Keep 5432 and 8080 closed. Preserve the platform's required outbound and ICMP rules. Review [instance setup](https://docs.oracle.com/en-us/iaas/Content/Compute/Tasks/launchinginstance.htm).
4. Upload only the administrator's OpenSSH **public** key. Store the private key securely. Verify the SSH host key against the instance boot console before accepting it. Connect as ubuntu.
5. Create a free hostname such as an available subdomain at [Duck DNS](https://www.duckdns.org/). Point it at the public IPv4 address. Check the record from outside the VM. Avoid stale IPv6 records. Keep DNS credentials off the host. Update or remove this record before releasing the address.

Oracle may reclaim idle instances. Check free allowances, VM health, disk space and DNS regularly. A lack of free capacity can require waiting or trying a different availability domain within the home region. Do not switch to a paid shape.

## Install a reviewed version

On a new, dedicated Ubuntu VM, use a clean root-owned release directory. Substitute your real DNS name. Confirm the checked-out commit matches the verified tag before installation.

```sh
sudo git clone --branch v1.15.0 --depth 1 https://github.com/abhinavbhatia2006/emergency-response-matching.git /opt/sahara
cd /opt/sahara/deploy/oracle
sudo git rev-parse HEAD
sudo bash install.sh your-name.duckdns.org
```

The installer adds Docker, builds the project from locked sources, starts the database, runs Flyway separately and grants runtime privileges. The bootstrap password is removed from the service environment before Caddy starts. The installer schedules backups, rehearses a restore and checks HTTPS. Failures after startup can leave the service online. To close public access run `sudo docker compose --env-file private/settings stop edge` in this directory.

- Privately retrieve the first admin password from `private/initial-admin` as root. Sign in over HTTPS, change it, remove the initial file and set up a second administrator. Never paste secrets or expanded Compose configuration into support tickets.
- Keep the root-only `private/settings` with the database. Back up SAHARA_DATA_KEY securely off the server before accepting any real data. A database dump alone cannot recover protected contact or authenticator data. See [account protection](operations.md#account-protection-and-upgrade-to-14) and [optional SMTP](operations.md#optional-mail-delivery). Keep the Docker volumes across upgrades. Never run `down -v` on this host.
- Test from another network. Verify HTTPS, the login flow, a synthetic match and the map. Management paths should return 404 externally. Check container health with `sudo docker compose --env-file private/settings ps`.
- Street tiles are opt-in. Follow the [OpenStreetMap usage policy](https://operations.osmfoundation.org/policies/tiles/). Arrange appropriate tile hosting before high traffic.

## Maintain and recover

The systemd timer runs daily around 02:00 UTC. Inspect it with `systemctl list-timers sahara-backup.timer` and `sudo journalctl -u sahara-backup.service`. Run `sudo bash cloud.sh backup` for a manual dump or `sudo bash cloud.sh drill` for an isolated restore and consistency checks. The last seven successful dumps are stored under `private/backups`. A drill or upgrade also counts toward retention.

Store encrypted copies off the VM on independent storage you control. The local timer alone cannot recover a lost disk or reclaimed instance. Include the private settings and a record of the deployed version. On a new isolated host, initialize the same database roles, restore the dump to an empty database with the same extensions available and follow the [recovery checks](operations.md#backup-and-recovery-drill) before routing traffic.

Before upgrading, verify the new tag, back up and rehearse a restore. Check out the reviewed tag in /opt/sahara without deleting private files. Rerun the installer with the same hostname. It stops traffic while migrating and replaces the application and proxy. Allow a maintenance window. If verification fails, close the gateway, check schema compatibility and use the previous reviewed release only when compatible. Review disk usage, security updates, base image digests and remaining free allowances at each release.
