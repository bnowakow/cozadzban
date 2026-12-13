#!/bin/bash
set -eu
if [[ $(hostname) == ovh.bnowakowski.pl ]]; then
    echo "Run this target from a laptop, not the deployment server." >&2
    exit 1
fi

host=$1
remote_dir=$2
umask 077
stage=$(mktemp -d .env.pull.XXXXXX)
socket="$stage/ssh"
step="connecting to $host"

cleanup() {
    status=$?
    if [[ -S $socket ]]; then
        ssh -S "$socket" -O exit "$host" >/dev/null 2>&1 || true
    fi
    rm -rf "$stage"
    if (( status != 0 )); then
        echo "Environment sync failed while $step (exit $status)." >&2
    fi
}
trap cleanup EXIT

for attempt in 1 2 3; do
    echo "Connecting to $host (attempt $attempt/3)"
    if ssh -o ConnectTimeout=10 -o ControlPersist=60 -S "$socket" -MNf "$host"; then
        break
    else
        status=$?
        if (( status != 255 || attempt == 3 )); then exit "$status"; fi
        sleep "$((attempt * 2))"
    fi
done

# Quote the directory for the remote shell. Fail closed if the master disappears.
remote_dir=$(printf '%s' "$remote_dir" | sed "s/'/'\\\\''/g")
remote() {
    ssh -T -S "$socket" -o ProxyCommand=false "$host" "cd '$remote_dir' && $1"
}

for file in .env.server .env.worker; do
    step="downloading $file"
    remote "cat $file" > "$stage/$file"
    step="checking that $file is nonempty"
    test -s "$stage/$file"
    step="verifying $file"
    remote "cmp -s $file -" < "$stage/$file"
done

step="preparing the laptop configuration"
cp "$stage/.env.worker" "$stage/.env"
step="activating the server configuration"
remote 'cp .env.server .env && cmp -s .env.server .env'
step="installing the laptop configuration"
for file in .env.server .env.worker .env; do
    mv -f "$stage/$file" "$file"
done
echo "Pulled server .env.server and .env.worker; activated server and laptop .env files"
