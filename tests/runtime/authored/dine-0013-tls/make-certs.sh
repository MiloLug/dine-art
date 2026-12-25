#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
# Writes src/Certs.java: a root, its leaves and their keys, good for a hundred years. Usage: make-certs.sh
set -euo pipefail
out="$(cd "$(dirname "$0")" && pwd)/src/Certs.java"
D=$(mktemp -d)
trap 'rm -rf -- "${D:?}"' EXIT
ec=(-newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes)
openssl req -x509 "${ec[@]}" -keyout "$D/root.key" -out "$D/root.pem" -days 36500 -subj "/CN=Dine test root" \
  -addext basicConstraints=critical,CA:TRUE
leaf() { # name subject extensions validity...
  local name=$1 subject=$2 extensions=$3; shift 3
  openssl req "${ec[@]}" -keyout "$D/$name.key" -out "$D/$name.csr" -subj "$subject"
  openssl x509 -req -in "$D/$name.csr" -CA "$D/root.pem" -CAkey "$D/root.key" -out "$D/$name.pem" \
    -extfile <(printf '%b' "$extensions") "$@"
}
server='subjectAltName=DNS:localhost\nextendedKeyUsage=serverAuth\n'
leaf SERVER /CN=localhost "$server" -days 36500
leaf EXPIRED /CN=localhost "$server" -not_before 20200101000000Z -not_after 20200201000000Z
leaf CLIENT "/CN=Dine test client" 'extendedKeyUsage=clientAuth\n' -days 36500
leaf KIOSK /CN=kiosk.test 'subjectAltName=DNS:kiosk.test\n' -days 36500
leaf CN_ONLY /CN=localhost 'extendedKeyUsage=serverAuth\n' -days 36500
openssl req -x509 "${ec[@]}" -keyout "$D/SELF_SIGNED.key" -out "$D/SELF_SIGNED.pem" -days 36500 -subj /CN=localhost \
  -addext subjectAltName=DNS:localhost
openssl req -x509 "${ec[@]}" -keyout "$D/OTHER_ROOT.key" -out "$D/OTHER_ROOT.pem" -days 36500 \
  -subj "/CN=Dine other root" -addext basicConstraints=critical,CA:TRUE
openssl req "${ec[@]}" -keyout "$D/BY_OTHER.key" -out "$D/BY_OTHER.csr" -subj /CN=localhost
openssl x509 -req -in "$D/BY_OTHER.csr" -CA "$D/OTHER_ROOT.pem" -CAkey "$D/OTHER_ROOT.key" -out "$D/BY_OTHER.pem" \
  -extfile <(printf '%b' "$server") -days 36500
constant() { # name file
  echo "    static final String $1 ="
  base64 -w 100 "$2" | sed 's/.*/            "&"/; $!s/$/ +/; $s/$/;/'
}
{
  echo '// make-certs.sh writes this file'
  echo 'final class Certs {'
  openssl x509 -in "$D/root.pem" -outform DER -out "$D/der" && constant ROOT "$D/der"
  for name in SERVER EXPIRED KIOSK CN_ONLY SELF_SIGNED; do
    openssl x509 -in "$D/$name.pem" -outform DER -out "$D/der" && constant "$name" "$D/der"
    openssl pkcs8 -topk8 -nocrypt -in "$D/$name.key" -outform DER -out "$D/der" && constant "${name}_KEY" "$D/der"
  done
  for name in OTHER_ROOT BY_OTHER; do
    openssl x509 -in "$D/$name.pem" -outform DER -out "$D/der" && constant "$name" "$D/der"
  done
  # few rounds: the test's VM interprets them
  openssl pkcs12 -export -in "$D/CLIENT.pem" -inkey "$D/CLIENT.key" -name client -passout pass:secret \
    -iter 1 -out "$D/der" && constant CLIENT_P12 "$D/der"
  echo '}'
} >"$out"
