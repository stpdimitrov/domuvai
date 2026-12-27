#!/usr/bin/env bash
# SEC10-01 (PM-SEC-010, ADR-017 §2.4) — a throwaway CA and a server certificate signed by it, for a test's TLS Postgres
# and the e2e run's Postgres and Keycloak. Never for a real deployment: the keys sit unencrypted in <dir>.
#
#   tools/test_tls.sh <dir> [extra-host ...]
#
# Writes <dir>/ca.crt, <dir>/server.crt and <dir>/server.key. The server's names are localhost, 127.0.0.1 and ::1, plus
# any extra host given (a name, or an IP address), so a client connecting with sslmode=verify-full checks its host.
set -euo pipefail
dir=${1:?usage: tools/test_tls.sh <dir> [extra-host ...]}; shift
mkdir -p "$dir"
san="DNS:localhost,IP:127.0.0.1,IP:::1"
for host in "$@"; do
  if [[ $host =~ ^[0-9.]+$ || $host == *:* ]]; then san="$san,IP:$host"; else san="$san,DNS:$host"; fi
done
cat > "$dir/openssl.cnf" <<CNF
[req]
distinguished_name = dn
prompt = no
[dn]
CN = domuvai throwaway test CA
[ca]
basicConstraints = critical, CA:TRUE
keyUsage = critical, keyCertSign, cRLSign
subjectKeyIdentifier = hash
[server]
basicConstraints = CA:FALSE
keyUsage = critical, digitalSignature, keyEncipherment
extendedKeyUsage = serverAuth
subjectAltName = $san
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid
CNF
openssl req -x509 -config "$dir/openssl.cnf" -extensions ca -newkey rsa:2048 -nodes -keyout "$dir/ca.key" -out "$dir/ca.crt" -days 2 2>/dev/null
openssl req -new -config "$dir/openssl.cnf" -subj /CN=localhost -newkey rsa:2048 -nodes -keyout "$dir/server.key" -out "$dir/server.csr" 2>/dev/null
openssl x509 -req -in "$dir/server.csr" -CA "$dir/ca.crt" -CAkey "$dir/ca.key" -set_serial "0x$(openssl rand -hex 8)" -days 2 \
  -extfile "$dir/openssl.cnf" -extensions server -out "$dir/server.crt" 2>/dev/null
rm -f "$dir/server.csr" "$dir/ca.key"   # nothing more is ever signed with this CA
chmod 600 "$dir/server.key"
