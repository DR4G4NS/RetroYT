#!/bin/bash
set -Eeuo pipefail
umask 077

# Never print decoded signing material or silently reuse files from another build.
: "${SIGNING_KEYSTORE_GITHUB:?Missing SIGNING_KEYSTORE_GITHUB}"
: "${SIGNING_PROPERTIES_GITHUB:?Missing SIGNING_PROPERTIES_GITHUB}"

for dest_file in retro.keystore retro.properties; do
  if [[ -e "$dest_file" ]]; then
    echo "Refusing to overwrite $dest_file" >&2
    exit 1
  fi
done

trap 'rm -f -- retro.keystore retro.properties' ERR

decode_env_to_file() {
  local env_var="${1}"
  local dest_file="${2}"
  printf '%s' "${!env_var}" | base64 --decode >"${dest_file}"
  test -s "$dest_file"
}

decode_env_to_file "SIGNING_KEYSTORE_GITHUB" "retro.keystore"
decode_env_to_file "SIGNING_PROPERTIES_GITHUB" "retro.properties"
