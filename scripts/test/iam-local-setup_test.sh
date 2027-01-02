#!/bin/sh

set -eu

repository_root="$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)"
setup_script="$repository_root/scripts/iam-local-setup.sh"
fake_bin="$repository_root/scripts/test/fixtures/iam-setup/bin"
test_directory="$(mktemp -d)"
trap 'rm -rf "$test_directory"' EXIT INT TERM
env_file="$test_directory/env"

fail() {
  echo "IAM local setup test failed: $1" >&2
  exit 1
}

# Runs one step in a shell that exported an outdated secret, and keeps what it prints. The optional
# second argument names an operation that fails.
run_setup() {
  env -i PATH="$fake_bin:$PATH" COMPOSE_ENV_FILES="$env_file" FAKE_DOCKER_DIRECTORY="$test_directory" \
    FAILING_OPERATION="${2:-}" IAM_BFF_CLIENT_SECRET=outdated \
    "$setup_script" "$1" >>"$test_directory/output" 2>&1
}

value() {
  sed -n "s/^$1=//p" "$env_file"
}

assert_output() {
  grep -Fq "$1" "$test_directory/output" || fail "expected the output to contain: $1"
}

assert_login() {
  [ "$(value IAM_SESSION_ENABLED) $(value IAM_OAUTH_ENABLED)" = "$1 $1" ] || fail "$2"
}

if run_setup secrets; then
  fail "a missing env file was accepted"
fi
assert_output "cp .env.example .env"

printf 'EMAIL_PROVIDER=disabled\n' >"$env_file"
if run_setup secrets; then
  fail "login was prepared without an email provider"
fi
assert_output "Email OTP verification"
[ "$(cat "$env_file")" = "EMAIL_PROVIDER=disabled" ] || fail "a refused run changed the env file"

# One secret is set, one is empty, and the signing-key settings are missing after an unfinished line.
printf '%s\n' EMAIL_PROVIDER=gmail IAM_SESSION_ENABLED=false IAM_OAUTH_ENABLED=false \
  IAM_BFF_CLIENT_SECRET=already-chosen-secret-of-32-chars IAM_SERVICE_CLIENT_SECRET= >"$env_file"
printf 'LAST=1' >>"$env_file"
run_setup secrets || fail "the missing secrets were not added"
[ "$(value IAM_BFF_CLIENT_SECRET)" = already-chosen-secret-of-32-chars ] || fail "an existing secret changed"
service_secret="$(value IAM_SERVICE_CLIENT_SECRET)"
[ "${#service_secret}" -ge 32 ] && [ "${#service_secret}" -le 72 ] ||
  fail "the generated client secret is not between 32 and 72 characters"
[ "$(value LAST)" = 1 ] || fail "the unfinished last line was damaged"
[ "$(value IAM_SIGNING_KEY_PROTECTION_VERSION)" = v1 ] || fail "the protection version is missing"
protection_key="$(value IAM_SIGNING_KEY_PROTECTION_KEYS | sed -n 's/^v1=//p')"
session_key="$(value WEB_SESSION_KEY)"
for key in "$protection_key" "$session_key"; do
  [ "$(printf '%s\n' "$key" | openssl base64 -d | wc -c | tr -d ' ')" = 32 ] ||
    fail "a generated encryption key is not 32 bytes"
done
assert_login false "login was turned on before the database was ready"

cp "$env_file" "$test_directory/first-run"
run_setup secrets || fail "a second run failed"
cmp -s "$env_file" "$test_directory/first-run" || fail "a second run changed the env file"

if run_setup register reconcile-oauth-clients; then
  fail "a failed operation was accepted"
fi
assert_output "the operation failed"
assert_login false "login was turned on although an operation failed"

: >"$test_directory/calls"
run_setup register || fail "the signing key and clients were not registered"
assert_login true "login was not turned on"
[ "$(grep -o 'IAM_OPERATOR_OPERATION=[a-z-]*' "$test_directory/calls" | tr '\n' ' ')" = \
  "IAM_OPERATOR_OPERATION=bootstrap-signing-key IAM_OPERATOR_OPERATION=reconcile-oauth-clients " ] ||
  fail "the operations did not run once each, in order"
[ "$(grep -c '^rm --force vk-platform-iam-operator-' "$test_directory/calls")" -ge 2 ] ||
  fail "an operator container was left running"
[ -z "$(cat "$test_directory/exported-secret")" ] || fail "an outdated exported secret reached Compose"

private_key="$(cat "$test_directory/private")"
public_key="$(cat "$test_directory/public")"
[ "$(printf '%s' "$private_key" | openssl base64 -d -A | openssl pkey -inform DER -pubout -outform DER |
  openssl base64 -A)" = "$public_key" ] || fail "the signing key pair does not match"

for secret in already-chosen-secret-of-32-chars "$service_secret" "$protection_key" "$session_key" \
  "$private_key"; do
  if grep -Fq -e "$secret" "$test_directory/output" "$test_directory/calls"; then
    fail "a secret was printed or passed as a command argument"
  fi
done

echo "IAM local setup tests passed"
