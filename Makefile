TEST_COMPOSE_PROJECT ?= vk-platform-test
SOURCE_ENV ?=

.PHONY: install dev dev-reset dev-prepare dev-web dev-api dev-iam dev-ai ai-prepare ai-status ai-stop iam-setup dev-monitor down logs \
	db-migrate-up db-migrate-down db-migrate-iam-up db-seed db-seed-local build \
	build-ai lint lint-web lint-api lint-iam lint-ai typecheck test test-setup test-web test-api test-iam test-ai \
	test-integration test-iam-login generate-persistence check-persistence-generation \
	check-persistence-boundaries test-persistence check-persistence dbdiagram check-dbdiagram check

install:
	npm install

dev-prepare:
	docker compose build api iam
	docker compose up --detach --wait postgres iam-postgres
	docker compose run --rm migrate
	docker compose run --rm iam-migrate

dev: dev-prepare
	docker compose up api iam web

dev-reset:
	docker compose down --volumes --remove-orphans
	docker compose build api iam
	docker compose up --detach --wait postgres iam-postgres
	docker compose run --rm migrate
	docker compose run --rm iam-migrate
	docker compose run --rm seed
	docker compose up api iam web

dev-web:
	npm run dev:web

dev-api:
	cd apps/api && go run ./cmd/server

dev-iam:
	cd apps/iam && ./gradlew bootRun

dev-ai: ai-prepare
	$(MAKE) dev-prepare
	docker compose run --rm seed
	AI_ENABLED=true docker compose --profile ai up --build api iam ai web

ai-prepare:
	./scripts/ollama-lifecycle.sh prepare

ai-status:
	./scripts/ollama-lifecycle.sh status

ai-stop:
	@docker compose --profile ai stop ai >/dev/null 2>&1 || \
		echo "AI container is already stopped or Docker is unavailable."
	./scripts/ollama-lifecycle.sh stop

iam-setup:
	./scripts/iam-local-setup.sh secrets
	$(MAKE) dev-prepare
	docker compose --profile tools build iam-operator
	./scripts/iam-local-setup.sh register

dev-monitor:
	docker compose logs --follow api iam

down:
	docker compose down

logs:
	docker compose logs --follow

db-migrate-up:
	cd apps/api && go run ./cmd/migrate up

db-migrate-down:
	cd apps/api && go run ./cmd/migrate down

db-migrate-iam-up:
	cd apps/iam && ./gradlew migrate

db-seed:
	cd apps/api && go run ./cmd/seed

db-seed-local:
	@if [ "$(SOURCE_ENV)" != "development" ] && [ "$(SOURCE_ENV)" != "production" ]; then \
		echo "Usage: make db-seed-local SOURCE_ENV=development|production" >&2; \
		exit 2; \
	fi
	docker compose build api
	docker compose up --detach --wait postgres
	docker compose run --rm migrate
	SOURCE_ENV=$(SOURCE_ENV) docker compose --profile tools run --rm db-seed-local

build: build-ai
	npm run build:web
	docker build --target runtime --tag vk-platform-api:local apps/api
	docker build --target runtime --tag vk-platform-iam:local apps/iam

build-ai:
	docker build --target runtime --tag vk-platform-ai:local apps/ai

lint: lint-web lint-api lint-iam lint-ai

lint-web:
	npm run lint:web

lint-api:
	@files="$$(cd apps/api && gofmt -l .)"; \
		if [ -n "$$files" ]; then \
			echo "Go files need formatting:"; \
			echo "$$files"; \
			exit 1; \
		fi
	cd apps/api && go vet ./...

lint-iam:
	docker build --target build --tag vk-platform-iam:build apps/iam

lint-ai:
	docker build --target lint --tag vk-platform-ai:lint apps/ai

typecheck:
	npm run typecheck:web

test: test-setup test-persistence test-web test-api test-iam test-ai

test-setup:
	./scripts/test/local-setup_test.sh

test-web:
	npm run test:web

test-api:
	docker build --target test --tag vk-platform-api:test apps/api

test-iam:
	docker build --target test --tag vk-platform-iam:test apps/iam

test-ai:
	docker build --target test --tag vk-platform-ai:test apps/ai

test-integration:
	@status=0; \
		docker compose --project-name $(TEST_COMPOSE_PROJECT) --profile test build migrate-test iam-migrate-test backend-integration iam-integration || status=$$?; \
		if [ $$status -eq 0 ]; then \
			docker compose --project-name $(TEST_COMPOSE_PROJECT) --profile test run --rm backend-integration || status=$$?; \
		fi; \
		if [ $$status -eq 0 ]; then \
			docker compose --project-name $(TEST_COMPOSE_PROJECT) --profile test run --rm iam-integration || status=$$?; \
		fi; \
		docker compose --project-name $(TEST_COMPOSE_PROJECT) --profile test down --volumes --remove-orphans; \
		exit $$status

test-iam-login:
	./scripts/test/iam-login_test.sh

generate-persistence:
	./scripts/generate-persistence.sh

check-persistence-generation:
	./scripts/check-persistence-generation.sh

check-persistence-boundaries:
	./scripts/check-persistence-boundaries.sh

test-persistence:
	./scripts/test/persistence-boundaries_test.sh
	./scripts/test/persistence-generation_test.sh

check-persistence: check-persistence-boundaries check-persistence-generation

dbdiagram:
	./scripts/generate-dbdiagram.sh

check-dbdiagram:
	./scripts/check-dbdiagram.sh

check: lint typecheck check-persistence check-dbdiagram test test-integration build
