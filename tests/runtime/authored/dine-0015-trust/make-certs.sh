#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
# Writes certificates of the test, good for a hundred years, as a Java class. Usage: make-certs.sh FILE [PACKAGE]
# Here, in dine-0016-host-roots and in dine-atl's tests/framework/platform.
set -euo pipefail
out=$(realpath -- "$1") package=${2:-}
D=$(mktemp -d)
trap 'rm -rf -- "${D:?}"' EXIT
ec=(-newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes)
root() { # name subject
  openssl req -x509 "${ec[@]}" -keyout "$D/$1.key" -out "$D/$1.pem" -days 36500 -subj "$2" \
    -addext basicConstraints=critical,CA:TRUE
}
sign() { # name issuer subject extensions validity...
  local name=$1 issuer=$2 subject=$3 extensions=$4; shift 4
  openssl req "${ec[@]}" -keyout "$D/$name.key" -out "$D/$name.csr" -subj "$subject"
  openssl x509 -req -in "$D/$name.csr" -CA "$D/$issuer.pem" -CAkey "$D/$issuer.key" -out "$D/$name.pem" \
    -extfile <(printf '%b' "$extensions") "$@"
}
server='subjectAltName=DNS:host.test\nextendedKeyUsage=serverAuth\nbasicConstraints=critical,CA:FALSE\n'
root ROOT "/CN=Dine trust root"
root OTHER_ROOT "/CN=Dine other root"
root IMPOSTOR_ROOT "/CN=Dine trust root"
sign INTERMEDIATE ROOT "/CN=Dine intermediate" 'basicConstraints=critical,CA:TRUE\nkeyUsage=critical,keyCertSign\n' -days 36500
sign SERVER INTERMEDIATE /CN=host.test "$server" -days 36500
sign EXPIRED INTERMEDIATE /CN=host.test "$server" -not_before 20200101000000Z -not_after 20200201000000Z
sign CLIENT INTERMEDIATE "/CN=Dine client" 'extendedKeyUsage=clientAuth\n' -days 36500
sign BY_LEAF SERVER "/CN=Dine by a leaf" "$server" -days 36500
sign BY_OTHER OTHER_ROOT /CN=host.test "$server" -days 36500
sign BY_IMPOSTOR IMPOSTOR_ROOT /CN=host.test "$server" -days 36500
root SELF_SIGNED /CN=host.test
{
  echo '// make-certs.sh of dine-art'"'"'s test dine-0015-trust writes this file'
  if [[ -n $package ]]; then echo "package $package;"; fi
  echo 'final class Certs {'
  for name in ROOT OTHER_ROOT IMPOSTOR_ROOT INTERMEDIATE SERVER EXPIRED CLIENT BY_LEAF BY_OTHER BY_IMPOSTOR SELF_SIGNED; do
    echo "    static final String $name ="
    openssl x509 -in "$D/$name.pem" -outform DER | base64 -w 100 | sed 's/.*/            "&"/; $!s/$/ +/; $s/$/;/'
  done
  echo '}'
} >"$out"
