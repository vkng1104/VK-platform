#!/bin/sh

# Signs in through the real IAM service and calls the Go API with the token it issues. Nothing else
# checks that `make iam-setup`, Compose, IAM and the API work together.
#
# It has its own Compose project, ports and settings, so it never touches the development data.
# It sends no email: a sign-in grant written to the database stands in for the emailed code.

set -eu

# Compose prefers exported values over an env file, so drop any that came from the real .env.
if [ -z "${IAM_LOGIN_TEST:-}" ]; then
  exec env -i IAM_LOGIN_TEST=1 HOME="$HOME" PATH="$PATH" "$0"
fi

repository_root="$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)"
cd "$repository_root"
test_directory="$(mktemp -d)"
export COMPOSE_PROJECT_NAME=vk-platform-login-test
export COMPOSE_ENV_FILES="$test_directory/env"

cleanup() {
  [ "$?" -eq 0 ] || docker compose logs --tail 60 iam api >&2 || true
  docker compose down --volumes --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$test_directory"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

fail() {
  echo "IAM login test failed: $1" >&2
  exit 1
}

# The later of two lines with the same name wins.
cat .env.example - >"$COMPOSE_ENV_FILES" <<'SETTINGS'
POSTGRES_PORT=25434
IAM_POSTGRES_PORT=25436
API_PORT=28080
IAM_PORT=28081
EMAIL_PROVIDER=gmail
EMAIL_FROM_ADDRESS=sender@example.com
GMAIL_CLIENT_ID=unused
GMAIL_CLIENT_SECRET=unused
GMAIL_REFRESH_TOKEN=unused
EMAIL_OTP_PEPPER=test-only-pepper-with-at-least-32-bytes
EMAIL_RATE_LIMIT_SECRET=test-only-rate-limit-with-at-least-32-bytes
SETTINGS

make iam-setup
docker compose up --detach --wait api iam

api=http://localhost:28080
iam=http://localhost:28081
account_id=8c359d35-f8d7-4e2f-a3f5-a14242fe621f
grant="$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=')"
verifier="$(openssl rand -hex 32)"
challenge="$(printf '%s' "$verifier" | openssl dgst -sha256 -binary | openssl base64 -A | tr '+/' '-_' | tr -d '=')"
redirect_uri="$(sed -n 's/^IAM_OAUTH_BFF_REDIRECT_URI=//p' "$COMPOSE_ENV_FILES")"
client="vk-platform-bff:$(sed -n 's/^IAM_BFF_CLIENT_SECRET=//p' "$COMPOSE_ENV_FILES")"

docker compose exec --no-TTY iam-postgres \
  psql --quiet --set ON_ERROR_STOP=1 --username vk_platform_iam --dbname vk_platform_iam <<SQL
INSERT INTO iam_identity.accounts (id, status, token_not_before, created_at, updated_at)
VALUES ('$account_id', 'active', now(), now(), now());
INSERT INTO iam_identity.verification_grants (
    id, purpose, account_id, identity_fingerprint, grant_digest, audience, expires_at, created_at
) VALUES (
    gen_random_uuid(), 'sign_in', '$account_id', sha256('test visitor'), sha256('$grant'),
    'vk-platform-web', now() + interval '5 minutes', now()
);
SQL

curl --fail --silent --show-error --output /dev/null --cookie-jar "$test_directory/cookies" \
  --user "$client" --header 'Content-Type: application/json' \
  --data "{\"grant\":\"$grant\",\"audience\":\"vk-platform-web\"}" \
  "$iam/api/v1/authentication/grants/exchange" || fail "IAM did not accept the sign-in grant"

callback="$(
  curl --silent --show-error --output /dev/null --write-out '%{redirect_url}' --get \
    --cookie "$test_directory/cookies" \
    --data response_type=code --data client_id=vk-platform-bff --data scope=api.access \
    --data state=test --data code_challenge_method=S256 --data "code_challenge=$challenge" \
    --data-urlencode "redirect_uri=$redirect_uri" "$iam/oauth2/authorize"
)"
code="$(printf '%s' "$callback" | sed -n "s|^$redirect_uri?code=\([^&]*\)&state=test\$|\1|p")"
[ -n "$code" ] || fail "IAM did not redirect to $redirect_uri with a code"

access_token="$(
  curl --fail --silent --show-error --user "$client" --data grant_type=authorization_code \
    --data "code=$code" --data "code_verifier=$verifier" \
    --data-urlencode "redirect_uri=$redirect_uri" "$iam/oauth2/token" |
    sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p'
)"
[ -n "$access_token" ] || fail "IAM did not issue an access token"

account="$(
  curl --fail --silent --show-error --header "Authorization: Bearer $access_token" \
    "$api/api/v1/me"
)" || fail "the API did not accept IAM's access token"
case "$account" in
  *"\"id\":\"$account_id\""*) ;;
  *) fail "the API returned another account: $account" ;;
esac

echo "IAM login test passed"
