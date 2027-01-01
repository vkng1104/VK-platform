#!/bin/sh

set -eu

# Maps changed repository paths, one per line on stdin, to the CI areas whose
# jobs must run, printed as `<area>=true|false` lines for $GITHUB_OUTPUT.
# Shared build files, paths this table does not recognize, and an empty list
# switch every area on, so an unknown change can never skip a check.

web=false
api=false
iam=false
ai=false
persistence=false
setup=false
dbdiagram=false
changed=false

enable_all() {
  web=true
  api=true
  iam=true
  ai=true
  persistence=true
  setup=true
  dbdiagram=true
}

while IFS= read -r path || [ -n "$path" ]; do
  [ -n "$path" ] || continue
  changed=true

  case "$path" in
    Makefile|docker-compose.yml|.github/workflows/*)
      enable_all
      ;;
    DESIGN.md|.cursor/*|.github/pull_request_template.md|apps/api/docs/*|apps/iam/docs/*|apps/web/docs/*)
      ;;
    AGENTS.md|README.md|.agents/*)
      setup=true
      ;;
    .env.example|scripts/*iam-*)
      iam=true
      setup=true
      ;;
    apps/api/dbdiagram/*|apps/iam/dbdiagram/*|config/dbdiagram/*)
      dbdiagram=true
      ;;
    apps/api/migrations/*)
      api=true
      persistence=true
      dbdiagram=true
      ;;
    apps/iam/src/main/resources/db/migration/*)
      iam=true
      persistence=true
      dbdiagram=true
      ;;
    apps/web/*|internal/content/*|package.json|package-lock.json|.nvmrc)
      web=true
      ;;
    apps/api/*)
      api=true
      persistence=true
      ;;
    apps/iam/*)
      iam=true
      persistence=true
      ;;
    apps/ai/*)
      ai=true
      ;;
    config/persistence/*|scripts/*persistence*)
      persistence=true
      setup=true
      ;;
    scripts/*dbdiagram*)
      dbdiagram=true
      setup=true
      ;;
    config/*|scripts/*)
      setup=true
      ;;
    *.md)
      ;;
    *)
      enable_all
      ;;
  esac
done

[ "$changed" = true ] || enable_all

printf 'web=%s\napi=%s\niam=%s\nai=%s\npersistence=%s\nsetup=%s\ndbdiagram=%s\n' \
  "$web" "$api" "$iam" "$ai" "$persistence" "$setup" "$dbdiagram"
