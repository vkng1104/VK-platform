# VK Platform

VK Platform is a systems-focused engineering portfolio. The monorepo contains a Next.js frontend, an independently deployable Go resource API, a Java IAM service, and service-owned PostgreSQL databases.

## Applications

- `apps/web` — Next.js portfolio with project, public experience, gated CV, and service status pages.
- `apps/api` — Go resource API with health and project-catalog domains.
- `apps/iam` — Java 25/Spring Boot IAM service with health and reusable email-verification domains.
- `apps/ai` — private Python/FastAPI semantic-retrieval runtime with an Ollama embedding adapter.

## Requirements

- Docker with Docker Compose
- Node.js 22+ and npm 10+ for host-side checks
- Go 1.25+ only when running the resource API or its checks outside Docker
- Java 25 only when running the IAM service or its checks outside Docker
- Ollama only when running the optional vector-search AI lab

## Local development

Create the local environment file once:

```bash
cp .env.example .env
```

Reset both Docker databases, migrate them, load the resource API's idempotent development seed, and run the frontend and services:

```bash
make dev-reset
```

For later starts, keep the current database data while applying migrations and running all applications:

```bash
make dev
```

The frontend is available at `http://localhost:3000`, public experience at `http://localhost:3000/experience`, verified CV access at `http://localhost:3000/cv`, the resource API at `http://localhost:8080`, and IAM Service at `http://localhost:8081`. Their PostgreSQL databases are exposed at `localhost:5434` and `localhost:5436` by default. In a second terminal, use `make dev-monitor` to follow both backend services, `make logs` to follow every container, or `make down` to stop the stack.

Neither service runs migrations automatically. Compose runs each service's migration command as a separate one-shot process before application startup.

## Vector search AI lab

`/labs/vector-search` is the first AI milestone. It embeds a visitor question and returns ranked passages from published project content with their cosine-similarity scores and source links. It is retrieval only: it does not generate an answer, retain a conversation, read IAM/CV data, or expose the Python runtime publicly.

The public request enters `POST /api/v1/ai/retrievals` on the Go API. Go applies input bounds, concurrency limits, request IDs, and a deadline, then calls `POST /internal/v1/retrievals` on the private Python service. Python loads published projects through the versioned Go API, chunks and embeds them at startup, and searches an immutable in-memory index. Neither service shares another service's database.

The AI path is opt-in and normal `make dev` remains model-independent.

Before the first AI run, install Ollama using the official installer:

```bash
# macOS or Linux
curl -fsSL https://ollama.com/install.sh | sh
```

On macOS, you can alternatively download and install [Ollama.app](https://ollama.com/download/mac). Windows developers can use the [official Windows installer](https://ollama.com/download/windows).

Confirm that the command is available:

```bash
ollama --version
```

Ollama does not need to run for normal development. When you want to use the AI lab, start it explicitly by opening `Ollama.app` or by keeping this command running in a separate terminal:

```bash
ollama serve
```

Verify the local server before starting the repository:

```bash
curl http://localhost:11434/api/tags
```

Then put a random internal token and the selected model in the ignored `.env` file:

```dotenv
AI_INTERNAL_TOKEN=replace-with-a-random-local-token
AI_EMBEDDING_MODEL=embeddinggemma:300m
```

Start the AI development stack explicitly:

```bash
make dev-ai
```

`make dev-ai` verifies that Ollama is reachable and downloads the selected model only when it is missing. Use `make ai-status` to see whether Ollama is reachable and which models are loaded. When finished, run `make ai-stop` to stop the Python AI container and immediately unload the selected model from memory; an Ollama application or server started outside this repository remains running but idle. Only the explicit `make dev-ai` path can download a model; `make dev`, image builds, automated tests, and CI never do.

The Python service is reachable only on the Compose network and requires the shared internal bearer token on retrieval routes. Health remains unauthenticated so Compose can observe readiness.

Both backend services keep PostgreSQL credentials separate from their connection URLs. The Go resource API uses `DATABASE_URL`, `DATABASE_USERNAME`, and `DATABASE_PASSWORD`; IAM uses the equivalent `IAM_DATABASE_*` variables. Local examples are defined in `.env.example`, while deployed passwords should come from the platform's secret store rather than a committed environment file.

The Go API checks IAM access tokens itself and requires `IAM_OAUTH_ISSUER`, `IAM_OAUTH_AUDIENCE`, and `IAM_JWKS_URL` to start. It loads IAM's public keys on first use, so public routes work while IAM is down. `GET /api/v1/me` is the first route that needs a signed-in user.

## API documentation

Each backend service serves its own OpenAPI 3.1 contract and Swagger UI:

- Resource API Swagger UI: `http://localhost:8080/api/docs/`
- Resource API OpenAPI YAML: `http://localhost:8080/api/docs/openapi.yaml`
- IAM Swagger UI: `http://localhost:8081/api/docs/`
- IAM OpenAPI YAML: `http://localhost:8081/api/docs/openapi.yaml`

Each contract describes only the routes owned by that service. IAM documents email-verification routes even when delivery is disabled by local configuration. Swagger UI permits `Try it out` only for GET operations; mutating email-verification requests must be sent deliberately with another HTTP client after the feature is configured.

Update the owning service's OpenAPI YAML and contract tests whenever a public handler contract changes.

## Email OTP verification

Email verification is disabled by default. When enabled, the IAM Service creates short-lived, purpose-bound challenges in its PostgreSQL database and sends six-digit codes through the Gmail API. It does not grant access to a resource by itself; a consuming feature decides what a successful verification authorizes.

Create a Google Cloud OAuth client, enable the Gmail API, and authorize the sender account once with offline access and only the `https://www.googleapis.com/auth/gmail.send` scope. Follow Google's [Gmail API authorization guide](https://developers.google.com/workspace/gmail/api/auth/web-server) to obtain a refresh token. Then set these values in the ignored `.env` file:

```dotenv
EMAIL_PROVIDER=gmail
EMAIL_FROM_ADDRESS=owner@gmail.com
GMAIL_CLIENT_ID=...
GMAIL_CLIENT_SECRET=...
GMAIL_REFRESH_TOKEN=...
EMAIL_OTP_PEPPER=replace-with-at-least-32-random-characters
EMAIL_RATE_LIMIT_SECRET=replace-with-a-different-32-character-secret
```

Use different random values for the OTP pepper and rate-limit secret. Never use the regular Gmail password, commit working credentials, or expose these variables to the frontend. Personal Gmail is intended only for the low-volume portfolio flow; the sender is isolated behind an interface so it can be replaced by a transactional provider later.

IAM retains terminal email-verification challenges for at least the 24-hour global throttling window and removes them in bounded background batches. The optional `EMAIL_VERIFICATION_CLEANUP_*` values in `.env.example` control the job; never configure retention below `PT24H`, because doing so would weaken the global rate limit.

When configured, the IAM Service exposes:

```text
POST /api/v1/email-verifications
POST /api/v1/email-verifications/{id}/verify
POST /api/v1/authentication/challenges
POST /api/v1/authentication/challenges/{id}/verify
```

The start request accepts an email and the supported `restricted_resource_access` purpose. Codes expire after five minutes, allow five attempts, and can succeed only once.

IAM counts code requests in Redis before it touches the database or Gmail. CV access and sign-in share these limits:

| Limit | Default |
| --- | --- |
| Wait between codes for one email | 1 minute |
| Codes for one email | 3 in 15 minutes |
| Codes for one visitor | 10 in 1 hour and 20 in 24 hours |
| Codes in total | 100 in 24 hours |

The `IAM_VERIFICATION_*` values in `.env.example` change them. IAM logs a warning when 80% of the total is used. If Redis is down, nobody can request a code, but signed-in visitors are not affected and `/readyz` stays ready.

`make dev` starts Redis. Elsewhere, set the `IAM_REDIS_*` values to one private Redis primary with a password and TLS. Redis Cluster does not work. Keep the `noeviction` policy, because evicting a key resets a limit, and turn on persistence, because losing the data resets all of them.

Behind a proxy, set `WEB_TRUSTED_PROXY_HOPS` to the number of proxies that add to `x-forwarded-for` (1 for a load balancer, 2 for Cloudflare and a load balancer), so that the web app can pass the visitor's address to IAM. It also needs `IAM_BFF_CLIENT_SECRET` and `IAM_SESSION_ENABLED=true`, which `make iam-setup` sets; without them all visitors share one limit. With the default of 0, as in local development, no per-visitor limit applies.

The authentication routes bind the same hardened challenge lifecycle to the internal `sign_in` purpose. A successful sign-in verification resolves one account for the normalized email fingerprint and returns a five-minute, audience-bound one-time grant. IAM stores only the grant's SHA-256 digest; raw emails and raw grants are not persisted. `IAM_AUTHENTICATION_AUDIENCE` and `IAM_AUTHENTICATION_GRANT_TTL` configure the intended consumer and lifetime.

Verification-email copy lives under `apps/iam/src/main/resources/mail/`. Subject, plain-text, and HTML templates use `{{CODE}}` and `{{EXPIRES_AT}}` placeholders and are packaged in the IAM application, so deployment does not require mounting template files.

## IAM login

IAM can turn a verified email code into a 30-day session with short-lived access tokens, which the Go API accepts on protected routes. This is off by default. To turn it on locally, configure email as described above, then run:

```bash
make iam-setup
make dev
```

Then sign in at `http://localhost:3000/sign-in`. `/account` shows the account ID that the Go API reads from your token.

`make iam-setup` adds the missing login secrets to `.env`, stores a signing key and the OAuth clients in IAM's database, and sets `IAM_SESSION_ENABLED` and `IAM_OAUTH_ENABLED` to `true`. Run it again after `make dev-reset`. If your shell loads `.env` by itself, reload it before `make dev`.

`docs/runbook.md` covers key rotation, leaked keys and client secrets.

### IAM OAuth client operations

Apply IAM migrations through V11 before running the operator. V11 preserves historical authorization references as disabled registrations when the original client is missing. Use distinct BFF and service IDs of up to 120 characters. Client secrets must be nonblank and contain 32–72 UTF-8 bytes.

Run the operator on one IAM instance with the intended deployment configuration. Set `IAM_OPERATOR_ACTOR` and a new `IAM_OPERATOR_OPERATION_ID` for each command. Reuse an ID only to retry the same command.

- Set `IAM_OPERATOR_OPERATION=reconcile-oauth-clients` after initial setup or a client ID change. Supply bootstrap secrets for new registrations. Reconciliation disables obsolete registrations in the managed `bff:` and `service:` namespaces and clears their credentials. Previously issued JWTs can remain valid until expiry. Check both client IDs first: reconciling with a wrong ID can disable the live client. Reconciling again with the correct ID restores it with the bootstrap secret, not a previously rotated one. IAM logs every registration it disables.
- For an expired credential, use `IAM_OPERATOR_OPERATION=rotate-oauth-client-secret` with `IAM_OPERATOR_CLIENT_ID`, `IAM_OPERATOR_CLIENT_SECRET` and an optional future `IAM_OPERATOR_CLIENT_SECRET_EXPIRES_AT`. Update the consuming service at cutover. Reconciliation preserves existing credentials and their expiry.
- When rotating the BFF secret, also set `IAM_BFF_CLIENT_SECRET` to the new value on every IAM instance and restart them, then update the BFF. The session endpoints compare against this variable, not the stored credential, so a mismatch returns 401.

Service token requests must specify at least one registered scope. Separate multiple scopes with spaces.

## Experience and verified CV access

`/experience` renders approved public professional content from `internal/content/cv/public/profile.json`. The `/cv` route never stores, renders, proxies, or downloads the CV document. It reveals a configured public Google Drive URL only after the visitor completes the reusable email OTP flow.

Configure these server-only values in the ignored `.env` file:

```dotenv
CV_ACCESS_SECRET=replace-with-at-least-32-random-characters
CV_GOOGLE_DRIVE_URL=https://drive.google.com/file/d/your-public-file-id/view
```

`CV_GOOGLE_DRIVE_URL` must use HTTPS and a supported `drive.google.com/file/d/...` or `drive.google.com/open?id=...` form. Never prefix either variable with `NEXT_PUBLIC_`, commit the real Drive URL, or include it in public content. The signed access cookie expires after 30 minutes and contains no email address, OTP, Drive URL, or personal data.

After verification, the dialog exposes Copy and Open controls plus an optional link to VirusTotal's URL scanner. The application does not automatically submit the CV URL to VirusTotal or any other third party.

## API error contract

Every API response includes a server-generated `X-Request-ID`. Public JSON errors repeat that value so a user can provide it when asking for support:

```json
{
  "code": "INVALID_OR_EXPIRED_CODE",
  "message": "The verification code is invalid or expired. Request a new code and try again.",
  "request_id": "0a1b2c3d4e5f67890123456789abcdef",
  "retryable": false
}
```

Clients must branch on the stable `code`, not the human-readable `message`. Validation failures can also include a `fields` object. Internal database, email-provider, and configuration details are logged with the same request ID but are never returned to clients.

Email verification uses these public errors:

| HTTP | Code | Client action |
| --- | --- | --- |
| 400 | `INVALID_REQUEST_BODY` | Send one valid JSON request object. |
| 400 | `INVALID_EMAIL` | Correct the email address. |
| 400 | `INVALID_VERIFICATION_PURPOSE` | Use a supported verification purpose. |
| 400 | `INVALID_VERIFICATION_ID` | Start a new verification request. |
| 400 | `INVALID_CODE_FORMAT` | Enter exactly six digits. |
| 422 | `INVALID_OR_EXPIRED_CODE` | Request a new code and try again. Missing, incorrect, expired, used, and attempt-exhausted challenges intentionally share this response. |
| 429 | `EMAIL_VERIFICATION_RATE_LIMITED` | Wait for the `Retry-After` period. |
| 503 | `EMAIL_DELIVERY_UNAVAILABLE` | Retry later. |
| 503 | `EMAIL_VERIFICATION_UNAVAILABLE` | Retry later. IAM cannot check the limits, so it sends no codes. |
| 500 | `INTERNAL_ERROR` | Retry later or provide `request_id` to support. |

## Seed local data from another environment

Set one or both read-only source URLs in the ignored `.env` file:

```dotenv
SEED_DEVELOPMENT_DATABASE_URL=postgres://...
SEED_PRODUCTION_DATABASE_URL=postgres://...
```

Then copy the selected environment's application data into the local Docker database:

```bash
make db-seed-local SOURCE_ENV=development
make db-seed-local SOURCE_ENV=production
```

The command exports the source before changing anything locally, never writes to the source database, preserves the local resource-database migration version, excludes the legacy transient email-verification table, and replaces the remaining local public-table data. IAM data is not copied. Only use production data when you are authorized to store it locally.

## Verification

```bash
make lint
make lint-ai
make typecheck
make test
make test-ai
make test-integration
make build
make build-ai
```

`make test-api`, `make test-iam`, and `make test-ai` build each service Dockerfile's `test` stage. AI tests use fake corpus and embedding providers and never contact Ollama. `make test-integration` runs the database-backed API and IAM integration-test stages against isolated service-owned tmpfs PostgreSQL databases.

## Persistence development

Backend services use ORM-first persistence behind narrow domain repository interfaces. Java IAM uses Spring Data JPA/Hibernate; the Go resource API is migrating to Ent-generated persistence. Generated database models remain private to their owning service and are never shared as HTTP, gRPC, or domain contracts.

Use the repository commands when changing persistence schemas or generated mappings:

```bash
make generate-persistence
make check-persistence-generation
make check-persistence-boundaries
make test-persistence
```

Generated infrastructure persistence handles standard create, update-by-ID, find-by-ID(s), and delete-by-ID(s) mechanics. Unique secondary lookups must be backed by database uniqueness; many-result lookups must be explicit and bounded; bulk deletes return affected counts; and upserts declare both a unique conflict target and the fields that may change. Domain/application ports remain use-case-specific and do not expose this generic capability set.

The boundary check flags handwritten application SQL, JPQL/HQL strings, and direct-driver persistence until the location is reviewed in `config/persistence/custom-query-registry.txt`. Complex, performance-sensitive, and database-specific queries may be retained when they use bound values, remain inside infrastructure, and have real persistence coverage. The registry records owner, reason, exact current count, disposition, and coverage; it is not a ban on SQL or a substitute for query review. Versioned Flyway and `golang-migrate` migrations remain reviewed SQL deployment artifacts and are outside this application-query registry.

Generator registrations live in `config/persistence/generators.txt`. Java build-generated metamodel output is not committed; deterministic Go Ent output will be committed and checked for drift once its generator is registered.

## Database diagrams

Each backend service keeps one generated [DBML](https://dbml.dbdiagram.io/docs/) file per PostgreSQL schema under `apps/<service>/dbdiagram/`, such as `apps/iam/dbdiagram/iam_identity.dbml` and `apps/iam/dbdiagram/iam_session.dbml`. Paste a file into [dbdiagram.io](https://dbdiagram.io) to view it. The files are rendered from the service's migrations, so do not edit them by hand:

```bash
make dbdiagram
make check-dbdiagram
```

`make dbdiagram` replays each service's migrations, in the order its migration tool applies them, into a throwaway `postgres:17-alpine` container and rewrites the files. Run it after adding or changing a migration and commit the result. `make check-dbdiagram` fails when the committed files no longer match the migrations; a data-only migration leaves them unchanged. Tables referenced from another schema appear as grey placeholders. Services are registered in `config/dbdiagram/services.txt`.

## CI behavior

- `.github/workflows/tests.yml` runs frontend, API/IAM/AI unit, setup, and multi-service integration tests for pull requests targeting `master`, including every pushed PR commit. It intentionally does not run after merge.
- `.github/workflows/lint.yml` runs frontend lint/type-checking, API formatting/vet checks, IAM compile, Python lint/type checks, ORM persistence boundary/generation checks, and the database-diagram check for pull requests targeting `master` and pushes to `master`.
- Both workflows start with a `changes` job that maps a pull request's changed files to CI areas with `scripts/ci/changed-areas.sh`, and each job runs only when its area changed. Shared build files (`Makefile`, `docker-compose.yml`, workflow files), unrecognized paths, and pushes to `master` run every job. Skipped jobs report success, so they never block a required check.

Configure the repository's `master` branch protection to require the PR test and lint checks before merging.

## Backend module layout

The resource API remains an independent Go module under `apps/api`. IAM is an independent Gradle project under `apps/iam` using Java 25, Spring Boot, Spring Security, Spring Modulith, JPA/Hibernate, Flyway, and PostgreSQL. The AI runtime is an independent locked Python project under `apps/ai`. Make, Docker, and CI enter each application explicitly.
