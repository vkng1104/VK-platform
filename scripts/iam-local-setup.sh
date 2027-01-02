#!/bin/sh

# Sets up IAM login for local development. Run it through `make iam-setup`.
#   secrets   adds the missing secrets to the env file
#   register  gives IAM's database a signing key and the OAuth clients, then turns login on
# Running it again is safe: secrets, keys and clients that already exist are kept.

set -eu

# The file Docker Compose reads. A shell that loaded an older copy of it would override the values
# written below, so drop those.
env_file="${COMPOSE_ENV_FILES:-.env}"
unset IAM_SESSION_ENABLED IAM_OAUTH_ENABLED IAM_BFF_CLIENT_SECRET IAM_SERVICE_CLIENT_SECRET \
  IAM_SIGNING_KEY_PROTECTION_KEYS IAM_SIGNING_KEY_PROTECTION_VERSION WEB_SESSION_KEY

operator_container="vk-platform-iam-operator-$$"

fail() {
  echo "IAM setup failed: $1" >&2
  exit 1
}

is_set() {
  grep -q "^$1=." "$env_file"
}

# Replaces the setting's line, or adds one at the end of the file.
set_value() {
  updated="$(NAME="$1" VALUE="$2" awk '
    BEGIN { prefix = ENVIRON["NAME"] "=" }
    index($0, prefix) == 1 { print prefix ENVIRON["VALUE"]; found = 1; next }
    { print }
    END { if (!found) print prefix ENVIRON["VALUE"] }
  ' "$env_file")"
  printf '%s\n' "$updated" >"$env_file"
}

add_secret() {
  if is_set "$1"; then
    echo "Kept $1."
    return
  fi
  set_value "$1" "$2"
  echo "Added $1 to $env_file."
}

secrets() {
  [ -f "$env_file" ] || fail "$env_file does not exist; run 'cp .env.example .env' first"
  # IAM does not start with login on and email off.
  grep -q '^EMAIL_PROVIDER=gmail' "$env_file" ||
    fail "sign-in codes need email; follow 'Email OTP verification' in README.md first"

  # IAM requires at least 32 characters, and bcrypt accepts at most 72 bytes.
  add_secret IAM_BFF_CLIENT_SECRET "$(openssl rand -hex 32)"
  add_secret IAM_SERVICE_CLIENT_SECRET "$(openssl rand -hex 32)"
  is_set IAM_SIGNING_KEY_PROTECTION_KEYS || set_value IAM_SIGNING_KEY_PROTECTION_VERSION v1
  add_secret IAM_SIGNING_KEY_PROTECTION_KEYS "v1=$(openssl rand -base64 32)"
  add_secret WEB_SESSION_KEY "$(openssl rand -base64 32)"
}

run_operation() {
  echo "Running $1..."
  docker compose --profile tools run --detach --name "$operator_container" \
    --env IAM_OPERATOR_OPERATION="$1" \
    --env IAM_OPERATOR_ACTOR=local-setup \
    --env IAM_OPERATOR_OPERATION_ID="$1-$(date +%Y%m%d%H%M%S)" \
    iam-operator >/dev/null

  # The container keeps running after its operation, so watch its log and then remove it.
  seconds_left=90
  until docker logs "$operator_container" 2>&1 | grep -q 'Completed explicit IAM operation'; do
    seconds_left=$((seconds_left - 1))
    if [ "$seconds_left" -eq 0 ] ||
      [ "$(docker inspect --format '{{.State.Running}}' "$operator_container")" != true ]; then
      docker logs --tail 25 "$operator_container" >&2
      fail "$1 did not complete; the IAM log is above"
    fi
    sleep 1
  done
  docker rm --force "$operator_container" >/dev/null
}

register() {
  trap 'docker rm --force "$operator_container" >/dev/null 2>&1 || true' EXIT
  trap 'exit 130' INT TERM

  # IAM encrypts this key pair into its database, or ignores it if it already has an active key.
  # It is never written to disk here.
  key_pair="$(openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 2>/dev/null)"
  IAM_OAUTH_SIGNING_KEY_ID="local-$(date +%Y%m%d%H%M%S)"
  IAM_OAUTH_SIGNING_PRIVATE_KEY_PKCS8_BASE64="$(
    printf '%s\n' "$key_pair" | openssl pkcs8 -topk8 -nocrypt -outform DER | openssl base64 -A
  )"
  IAM_OAUTH_SIGNING_PUBLIC_KEY_X509_BASE64="$(
    printf '%s\n' "$key_pair" | openssl pkey -pubout -outform DER | openssl base64 -A
  )"
  export IAM_OAUTH_SIGNING_KEY_ID IAM_OAUTH_SIGNING_PRIVATE_KEY_PKCS8_BASE64 \
    IAM_OAUTH_SIGNING_PUBLIC_KEY_X509_BASE64

  run_operation bootstrap-signing-key
  run_operation reconcile-oauth-clients

  set_value IAM_SESSION_ENABLED true
  set_value IAM_OAUTH_ENABLED true
  echo "IAM login is on. Start the stack with 'make dev', or restart it if it was already running."
}

case "${1:-}" in
  secrets)
    secrets
    ;;
  register)
    register
    ;;
  *)
    echo "Usage: $0 secrets|register" >&2
    exit 2
    ;;
esac
