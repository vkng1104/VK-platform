#!/bin/sh

set -eu

repository_root="$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)"
cd "$repository_root"

fail() {
  echo "local setup test failed: $1" >&2
  exit 1
}

docker compose config --quiet
make -n dev >/dev/null
make -n dev-reset >/dev/null
make -n dev-iam IAM_DATABASE_URL=jdbc:postgresql://example >/dev/null
make -n dev-ai AI_INTERNAL_TOKEN=example AI_EMBEDDING_MODEL=example >/dev/null
make -n ai-prepare AI_INTERNAL_TOKEN=example AI_EMBEDDING_MODEL=example >/dev/null
make -n ai-status >/dev/null
make -n ai-stop AI_EMBEDDING_MODEL=example >/dev/null
make -n iam-setup >/dev/null
make -n test-iam-login >/dev/null
make -n lint-ai >/dev/null
make -n test-ai >/dev/null
make -n build-ai >/dev/null
make -n db-migrate-iam-up IAM_DATABASE_URL=jdbc:postgresql://example >/dev/null
make -n db-seed-local SOURCE_ENV=development >/dev/null
make -n generate-persistence >/dev/null
make -n check-persistence >/dev/null
make -n test-persistence >/dev/null
make -n dbdiagram >/dev/null
make -n check-dbdiagram >/dev/null

monitor_command="$(make -n dev-monitor)"
case "$monitor_command" in
  *"docker compose logs --follow api iam"*) ;;
  *) fail "dev-monitor does not follow both backend services" ;;
esac

grep -Fq 'npm run dev --workspace @vk-platform/web -- --hostname 0.0.0.0' docker-compose.yml ||
  fail "the Compose web service does not forward Next.js arguments correctly"
if grep -Fq 'npm run dev:web -- --hostname' docker-compose.yml; then
  fail "the Compose web service still uses the broken nested npm argument forwarding"
fi
grep -Fq 'IAM_BASE_URL: http://iam:8081' docker-compose.yml ||
  fail "the Compose web service does not target the IAM service"
# `make iam-setup` adds only secrets to .env, so an older .env relies on these defaults.
for setting in IAM_AUTHENTICATION_AUDIENCE IAM_BFF_CLIENT_ID IAM_OAUTH_BFF_REDIRECT_URI; do
  default="$(sed -n "s/.*\${$setting:\(.*\)}.*/\1/p" apps/iam/src/main/resources/application.yml)"
  grep -Fq "$setting: \${$setting:-$default}" docker-compose.yml ||
    fail "the Compose web service and IAM have different defaults for $setting"
done
grep -Fq 'context: ./apps/iam' docker-compose.yml ||
  fail "the Compose IAM service is missing"
grep -Fq 'context: ./apps/ai' docker-compose.yml ||
  fail "the private Compose AI service is missing"
grep -Fq 'AI_RUNTIME_BASE_URL: http://ai:8090' docker-compose.yml ||
  fail "the API does not target the private AI runtime"
grep -Fq 'AI_RESOURCE_API_BASE_URL: http://api:8080' docker-compose.yml ||
  fail "the AI runtime does not target the versioned resource API"
grep -Fq 'iam-postgres:' docker-compose.yml ||
  fail "the Compose IAM database is missing"
if grep -Eq '^[[:space:]]+(DATABASE_URL|TEST_DATABASE_URL): postgres://[^[:space:]]+@' docker-compose.yml; then
  fail "a Compose API runtime database URL still contains credentials"
fi
grep -Fq 'DATABASE_USERNAME: vk_platform' docker-compose.yml ||
  fail "the Compose API database username is missing"
grep -Fq 'DATABASE_PASSWORD: vk_platform' docker-compose.yml ||
  fail "the Compose API database password is missing"
grep -Fq 'TEST_DATABASE_USERNAME: vk_platform' docker-compose.yml ||
  fail "the Compose API test database username is missing"
grep -Fq 'TEST_DATABASE_PASSWORD: vk_platform' docker-compose.yml ||
  fail "the Compose API test database password is missing"
if grep -Eq '^(DATABASE_URL|TEST_DATABASE_URL)=postgres://[^[:space:]]+@' .env.example; then
  fail "an example API runtime database URL still contains credentials"
fi

if git ls-files --error-unmatch go.work >/dev/null 2>&1; then
  fail "go.work is still tracked"
fi
git check-ignore --quiet go.work || fail "go.work is not ignored"
git check-ignore --quiet go.work.sum || fail "go.work.sum is not ignored"

grep -q '^  pull_request:' .github/workflows/tests.yml || fail "PR tests trigger is missing"
if grep -q '^  push:' .github/workflows/tests.yml; then
  fail "PR tests must not run after pushes to master"
fi
grep -q '^  pull_request:' .github/workflows/lint.yml || fail "PR lint trigger is missing"
grep -q '^  push:' .github/workflows/lint.yml || fail "master lint trigger is missing"
grep -q '^          - iam$' .github/workflows/tests.yml || fail "IAM tests are missing from CI"
grep -q '^          - ai$' .github/workflows/tests.yml || fail "AI tests are missing from CI"
grep -q '^  iam:$' .github/workflows/lint.yml || fail "IAM compile checks are missing from CI"
grep -q '^  ai:$' .github/workflows/lint.yml || fail "AI lint checks are missing from CI"
grep -q '^  persistence:$' .github/workflows/lint.yml || fail "persistence architecture checks are missing from CI"
grep -q '^  changes:$' .github/workflows/lint.yml || fail "lint does not detect changed areas"
grep -q '^  changes:$' .github/workflows/tests.yml || fail "PR tests do not detect changed areas"
grep -q '^  dbdiagram:$' .github/workflows/lint.yml || fail "dbdiagram checks are missing from CI"
grep -Fq 'config/persistence/custom-query-registry.txt' README.md ||
  fail "the reviewed custom-query registry is not documented"
if [ -e config/persistence/raw-query-allowlist.txt ]; then
  fail "the obsolete raw-query allow-list still exists"
fi

"$repository_root/scripts/test/repository-policy_test.sh"
"$repository_root/scripts/test/db-seed-local_test.sh"
"$repository_root/scripts/test/ollama-lifecycle_test.sh"
"$repository_root/scripts/test/iam-local-setup_test.sh"
"$repository_root/scripts/test/changed-areas_test.sh"
"$repository_root/scripts/test/dbdiagram_test.sh"

echo "local setup tests passed"
