# OVH SSH timeouts during environment sync

**13 December 2026, evening in Europe/Warsaw. Cause unresolved.** The MacBook
could reach TCP port 443 on `146.59.13.67` while TCP port 22 timed out. An earlier
SSH session to the same IP succeeded. No server logs or firewall state have
been checked yet. Fail2Ban is one hypothesis.

## Evidence from the MacBook, in order

| Check | Result |
|---|---|
| Original `make sync-env-files-from-server-to-laptop` | SSH timed out reading the server banner during key exchange. Make reported error 255. |
| `ssh -vvv -o ConnectTimeout=10 ovh.bnowakowski.pl hostname` | Connected to `146.59.13.67:22`, authenticated with a public key, printed `ovh.bnowakowski.pl` and exited 0. |
| Original pull retried | Connection closed by the peer after about 23 seconds. Make reported error 255. |
| Revised laptop pull using one shared SSH connection | All three initial connection attempts timed out, each with a 10-second limit. Exit 255 after about 36 seconds including backoff. No files transferred or activated on this run. |
| `nc -vz -G 5 146.59.13.67 22` | TCP connection timed out. |
| `nc -vz -G 5 146.59.13.67 443` | TCP connection succeeded. |

The last failure occurred before authentication. The port 443 check establishes
TCP reachability only. It cannot identify where port 22 traffic was lost.
The laptop's public IPv4 address at the time and a comparison from another
network are still unknown.

## Read-only investigation for Codex on OVH

Run `hostname` first. These checks are for `ovh.bnowakowski.pl` in
`/home/sup/docker/cozadzban.pl`. **Never run Gradle tests or make test here.**
Both sync targets are laptop-only. Keep the current administrative session open.
Do not print environment files, restart services, change firewall rules or
unban addresses during diagnosis.

Check the current listener and inspect a broad window around the incident.
All times below use Europe/Warsaw. The exact minute of each attempt was not recorded.

```sh
TZ=Europe/Warsaw date '+%Y-%m-%d %H:%M:%S %z'
systemctl is-active ssh.service ssh.socket
sudo ss -lntp 'sport = :22'
sudo env TZ=Europe/Warsaw journalctl --no-pager -o short-iso \
  --since '2026-12-13 19:00:00' --until '2026-12-13 21:00:00' \
  -u ssh.service -u ssh.socket -u fail2ban.service
```

Check which firewall and ban mechanisms are present. Run the jail check only
if the listed jails include `sshd`. Check any other SSH jail by its actual name.

```sh
sudo fail2ban-client status
sudo fail2ban-client status sshd
sudo zgrep -hE '^2026-12-13 (19|20):.*(Ban|Unban) ' /var/log/fail2ban.log*
sudo nft list ruleset
sudo iptables -S
```

- Find the successful public-key login for `sup` and correlate its source IP
  with the laptop if possible. Other machines also connect to this host.
  Compare ban and unban times with that login. A current empty ban list
  cannot rule out an expired ban. Check the timezone of file-based logs.
- Look for SSH restarts, connection throttling or drops, and matching firewall
  rules or counters. A listener today cannot establish its state during the incident.
- If the logs are inconclusive, coordinate a fresh port 22 check from the Mac
  and compare it with a phone hotspot. Record the Warsaw timestamp and public
  IPv4 for each attempt. Check OVH network firewall settings if available.
  Missing SSH log entries alone cannot locate a dropped connection.

Report the evidence, any gaps in access or log retention, and the smallest
justified next step. Redact client addresses and unrelated log entries in
committed notes. After connectivity is restored, verify from the MacBook with
`ssh -o ConnectTimeout=10 ovh.bnowakowski.pl hostname` before retrying the pull,
which activates both server and laptop configurations.
