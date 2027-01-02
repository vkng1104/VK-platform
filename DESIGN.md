# VK Platform Application Design

This document defines the application-level structure for VK Platform. It combines pragmatic Atomic Design on the frontend with strict modular-monolith boundaries on the backend.

The goal is consistency without ceremony: introduce a layer or abstraction only when it owns a real responsibility.

## 1. Dependency Flow

```text
Next.js route
  -> feature API/client boundary
  -> Go HTTP handler
  -> application service
  -> domain repository interface
  -> ORM-backed PostgreSQL repository adapter
```

Transport, application, domain, and persistence models are separate when their responsibilities differ. Dependencies point inward; infrastructure does not define business behavior.

## 2. Frontend Structure

Use pragmatic Atomic Design under `apps/web/src`:

```text
app/                         Next.js routes and route metadata
components/
  atoms/                     Small visual or native-control primitives
  molecules/                 Reusable combinations of atoms and content
  organisms/                 Complete page sections
  templates/                 Layout-only shells and slots
features/
  <domain>/
    api.ts                   Wire DTOs and HTTP calls
    model.ts                 UI/domain mapping when needed
    format.ts                Domain-specific presentation helpers
lib/                         Cross-domain HTTP and framework utilities
```

### Atomic responsibilities

- **Atoms** are small primitives such as badges, buttons, tags, inputs, or status indicators. They must not fetch data or import higher-level components.
- **Molecules** combine atoms into a focused reusable pattern such as a project card. They receive data and callbacks through props and do not own route-level fetching.
- **Organisms** compose atoms and molecules into a complete section such as project navigation, a featured-project grid, or a project list.
- **Templates** define layout and slots. They do not fetch domain data or contain feature-specific business rules.
- **Routes** own route params, metadata, server-side fetching, `notFound()`, redirects, and loading/error composition. Keep reusable visual markup out of route files.

Do not manufacture one-use atoms merely to satisfy the hierarchy. Extract a component when it has a coherent responsibility, reuse value, or meaningful behavior to test.

### Feature and API boundaries

- Keep backend wire types in `features/<domain>/api.ts` with the API's exact `snake_case` field names.
- Centralize base URL handling, error parsing, timeouts, and shared fetch behavior under `lib/`.
- Map wire DTOs to a separate view model only when the UI benefits from a different shape; do not let mapping logic leak across components.
- Keep domain formatting and selection logic in the feature folder rather than inside atoms or templates.

### Next.js server and client boundaries

- Components are Server Components by default.
- Add `"use client"` only at the smallest interactive boundary that needs hooks, event handlers, browser APIs, or a client-only provider.
- Server routes fetch data and pass serializable props down. Do not move an entire page to the client for one interactive child.

### Frontend conventions

- Use PascalCase component filenames and named exports.
- Name prop types `<Component>Props` and hooks `use<Behavior>`.
- Prefer semantic HTML, visible focus states, labels, useful accessible names, and keyboard-operable interactions.
- Test user-visible behavior through semantic roles and names. Avoid tests coupled to Tailwind classes or component internals.

## 3. Backend Structure

Use a Go modular monolith organized by domain:

```text
apps/api/
  cmd/server/main.go            Composition root only
  internal/
    <domain>/
      model.go                  Domain entities and value types
      dto.go                    HTTP request/response DTOs and mappings
      errors.go                 Sentinel or typed domain errors
      repository.go             One narrow persistence port/adapter per table, with domain mapping
      service.go                Validation and application orchestration
      handler.go                HTTP adapter and route mounting
    platform/
      database/                 PostgreSQL connection lifecycle
      httpx/                    Shared strict JSON helpers
  migrations/                  Ordered reversible SQL
```

Keep domain packages focused. Do not create a generic repository or generic service framework at the domain/application boundary. Define narrow interfaces near the consumer that needs them and inject implementations through constructors. Framework-generated CRUD remains an infrastructure detail and must not replace use-case-specific repository ports.

### HTTP handler contract

Handlers are transport adapters. For every endpoint, follow this order:

1. Read path/query parameters or decode a transport request DTO.
2. Bound JSON request bodies before decoding.
3. Reject unknown JSON fields.
4. Accept exactly one JSON object and require EOF afterward.
5. Map transport DTOs to application/service requests explicitly.
6. Invoke the service; do not implement business or persistence rules in the handler.
7. Map domain errors with `errors.Is` to stable status codes and public error codes.
8. Log unexpected internal causes with request context without returning SQL or infrastructure details.
9. Map domain results to response DTOs explicitly.
10. Serialize JSON through the shared response helper.

Use a 1 MiB default maximum JSON body unless an endpoint documents a smaller bound. All public JSON fields, including nested fields and timestamps, require explicit `snake_case` tags.

Read-only endpoints still use response DTOs and explicit domain-to-transport mapping. Do not serialize repository records or domain entities directly.

### Services

- Services own input validation, business rules, ordering, and collaborator orchestration.
- Services make every business decision in a use case: which rows change and in what order, which timestamps, reasons, statuses, and defaults apply, and any clamp or correction of an input value. Repositories only carry those decisions out.
- When one use case changes several tables, the service calls each table's repository in turn inside one transaction. Do not hide that orchestration in a repository adapter.
- Validate business-facing formats such as URLs, slugs, and non-blank text in the service layer so callers receive useful domain errors before persistence.
- Services know nothing about HTTP status codes, JSON, or concrete database clients.
- Accept application request structs and return domain/result structs.
- Return sentinel or typed domain errors and wrap underlying causes with `%w` so callers can use `errors.Is`.
- Inject clocks and external dependencies when behavior depends on them. Validate required constructor dependencies.

### Repositories and PostgreSQL

- One repository owns one table. Its methods only read, lock, insert, update, or delete rows of that table (its persistence entity) and map them to and from the domain object. A repository never writes a second table and never calls another repository.
- A read may eager-load child rows that exist only as part of the stored thing, such as a project's technology links, so the domain object is built in one query. This is read-only: writes to those child rows still go through their own repository.
- Repositories make no business decisions. Timestamps, reasons, and statuses come from the caller, either as arguments or as a domain-object transition the caller already applied. A repository does not choose, default, or clamp them, and does not decide which other rows must change. A filter that defines the method's scope, such as "only rows not invalidated yet" or "only sessions of this account", is fine.
- Name a repository after the stored thing its table holds, such as `AuthenticationSessionRepository` or `OAuthAuthorizationRepository`. A repository named after an action, such as `AccountAuthenticationInvalidationRepository`, is a sign that its logic belongs in a service.
- Repository adapters own ORM use, persistence-to-domain mapping, and database error translation.
- Use Spring Data JPA/Hibernate for Java services and Ent-generated persistence for Go services by default.
- Keep JPA entities, Spring Data repositories, Ent nodes, and generated mutation/query builders inside infrastructure. Never return them from application services or serialize them through HTTP/gRPC.
- A Java JPA entity whose identifier the application assigns before its first Spring Data `save()` extends the IAM service's shared `platform.persistence.AbstractAssignedIdEntity<ID>`. Without it, `save()` sees a non-null ID, merges, and runs a select before every insert. The base class is infrastructure-only: only `infrastructure.persistence` packages may use it, and it must not leak into domain or application code.
- With that base class, a newly constructed entity always means an insert. Update an existing row by loading it and changing the managed entity; never save a detached copy to disguise an upsert. Keep the `@Id` mapping and `getId()` in the concrete entity, and never write a module-local copy of the newness logic.
- Generated infrastructure persistence should provide routine create, update-by-ID, find-by-ID, find-by-IDs, delete-by-ID, and delete-by-IDs capabilities when the entity supports those operations. Application services still call narrow methods named for domain use cases; do not expose arbitrary `save` or `update` operations across the repository port.
- Treat generated access patterns as explicit contracts. A unique lookup returns zero or one result and requires a matching database `UNIQUE` constraint; a non-unique lookup is named as a many-result operation and must be bounded or paginated. Do not change a method's return cardinality implicitly from metadata such as `unique=true`.
- Name destructive multi-row operations explicitly, return their affected-row count, and bound their scope. Generate an upsert only for a database-enforced unique conflict target, and declare which mutable fields may be updated on conflict.
- Map ORM not-found, constraint, locking, and driver failures to domain errors. Never expose raw database errors through HTTP.
- Make multi-table writes atomic through the service's transaction. Java repositories join the service's `@Transactional` boundary; Go repositories accept the transaction explicitly.
- Keep ORM queries bounded and aligned with indexes. Review generated SQL, fetch plans, query counts, and execution plans for security-critical or hot paths.
- Prefer generated repository methods, ORM predicates/specifications, typed criteria, eager-loading plans, and generated mutations before a lower-level query tool.
- Use a type-safe SQL DSL or handwritten SQL/JPQL/HQL when generated ORM APIs cannot express a complex operation clearly and correctly, or when measurement proves that a lower-level query is required for acceptable performance.
- Register every handwritten application query location in `config/persistence/custom-query-registry.txt`. The registry records ownership, why custom persistence is justified, whether it is retained or scheduled for migration, and its test coverage. Registration makes the decision reviewable; it does not make unsafe SQL acceptable.
- Require bound values, bounded work, safe identifier/order construction, real PostgreSQL coverage, and execution-plan/index review for hot or performance-motivated custom queries. Never construct SQL by concatenating untrusted input.
- Use bounded contexts for connection startup, queries, and shutdown.

The persistence capability names are semantic rather than a shared generated API. Java normally declares Spring Data repository methods; Go normally uses Ent schema metadata and typed builders. If repeated project-specific access patterns later justify generation, Java may use a service-local annotation processor and Go may use Ent annotations/templates. Do not create one cross-language persistence annotation model.

### Persistence code generation

- Keep Java and Go persistence generation service-local; do not create a cross-language database model.
- Keep the same cardinality and safety semantics across languages, but use each ecosystem's native declaration mechanism. A Java annotation and a Go Ent annotation/template may describe equivalent behavior without sharing implementation code.
- Java builds generate JPA static metamodel sources from service-owned entities. Build-generated Java sources are not committed.
- Go services commit deterministic Ent-generated sources so ordinary builds do not run or download generators implicitly.
- Pin generator dependencies and expose generation through root `make generate-persistence` and `make check-persistence-generation` commands.
- CI regenerates persistence artifacts and fails on drift.
- Generated persistence code is not a network contract. Cross-service models come only from versioned HTTP/OpenAPI or Protobuf/gRPC contracts.

### Migrations and seed data

- Use ordered `.up.sql` and `.down.sql` migration pairs.
- Prefer UUID primary keys, plural `snake_case` table names, `TIMESTAMPTZ`, explicit foreign keys, and database-enforced structural invariants such as `NOT NULL`, `UNIQUE`, relationship integrity, and essential numeric ranges.
- Do not duplicate application-owned URL, slug, or text-format validation as database checks unless the database must enforce the rule across multiple independent writers.
- Add indexes for actual query shapes, not speculatively.
- Keep migrations structural. Put development/demo records in an idempotent seed file or seed command.
- Never auto-run migrations from the API process; migration and startup are separate operations.
- Never enable Hibernate or Ent automatic schema mutation in deployed application startup. Flyway and `golang-migrate` remain the production migration histories/runners.
- Generated migration SQL may be used as a starting point, but it must be reviewed, constrained, versioned, and paired with the repository's required rollback before merge.

### Composition root

`cmd/server/main.go` loads configuration, opens infrastructure, constructs repositories and services, mounts handlers, configures bounded server timeouts, and owns graceful shutdown. It must not contain SQL or business rules.

## 4. API Contract

Use versioned routes under `/api/v1`. Success responses may use a named resource envelope when returning a collection. Errors use a stable shape:

```json
{
  "code": "PROJECT_NOT_FOUND",
  "message": "The requested project was not found."
}
```

Messages are safe for clients. Logs retain the wrapped internal cause.

### Pagination

Choose pagination per list by how large it can grow and how it changes:

- **Keyset by default for unbounded or append-only lists**, such as audit and security events, token history, and admin lists across all accounts. Order by a stable, unique key such as `(created_at DESC, id DESC)`, filter with `WHERE (created_at, id) < (:last_created_at, :last_id)`, back it with a matching index, and return an opaque `next_cursor` (`null` on the last page) instead of totals. Offsets slow down as they grow and skip or repeat rows while new ones arrive.
- **Offset pages for small, bounded lists**, such as one account's active sessions, where page numbers and totals help the client and the list stays a few dozen rows. Use zero-based `page` and `size` query parameters with a documented maximum `size`.
- An offset list carries its items in a named envelope key next to a shared `page` block: `{ "sessions": [...], "page": { "number", "size", "total_elements", "total_pages" } }`. In the IAM service, ports, services and module APIs return `platform.pagination.PageResult<T>`, and web mappers build the `page` block with `platform.web.PageMetadata.of(...)`. Spring Data's `Page` stays inside the persistence adapter.

## 5. Testing Ownership

- **Generation checks** prove persistence generation is deterministic and committed generated artifacts are current.
- **Persistence integration tests** run real repository adapters and migrations against PostgreSQL. They prove mappings, filters, ordering, nullable values, constraints, transactions, locking, and database-owned invariants.
- **Query-shape tests** cover representative collection/detail paths where N+1 behavior or unbounded loading is a material risk.
- **Service tests** instantiate services with focused fakes or stubs and prove validation, business combinations, orchestration, and error propagation.
- **Handler tests** use the real router with `httptest`. They prove routing, strict decoding, DTO mapping, `snake_case` serialization, stable error mapping, and non-leaking failures.
- **Frontend feature tests** prove API URLs, wire mapping, error behavior, and any feature-owned selection or formatting.
- **Component and route tests** cover meaningful conditional UI and user flows without duplicating already-proven lower-layer branches.

Build-tag slow integration suites when they need external services. Keep fixtures isolated and cleanup deterministic. Report integration suites as not run when their required test dependency is unavailable; never silently replace PostgreSQL behavior with mocks.

## 6. Current Project Data Flow

Projects are a database-backed, read-only public catalog:

```text
Next.js Server Component
  -> projects feature API client
  -> GET /api/v1/projects or /api/v1/projects/{slug}
  -> project HTTP handler
  -> project service
  -> PostgreSQL project repository adapter
```

The public API exposes only published projects. Administrative writes and a CMS are separate future features. PostgreSQL is the single runtime source of truth; do not keep a second Markdown project catalog after migration.

### Protected requests

```text
request with an IAM access token
  -> auth.Middleware.RequireUser
  -> auth.Verifier                 signature, issuer, audience, lifetime
  -> auth.KeyCache                 IAM public keys, cached in memory
  -> handler                       reads auth.UserFromContext
```

- Wrap each protected route with `RequireUser` where its handler registers it. Routes are public unless wrapped.
- The API never calls IAM to check a request. It reloads the public keys after the cache lifetime IAM advertises (at most 5 minutes), or when a token names an unknown key.
- After a failed key fetch, the next request can retry once the delay has elapsed from the start of the attempt. Delays double from 10 to 20 to 40 to 60 seconds, with up to 20% jitter bounded to 10–60 seconds. A successful fetch restores the 10-second minimum interval. Each fetch has a 2-second timeout.
- When IAM is unreachable, cached keys are trusted for up to 1 hour. After that, protected routes answer 503 and public routes keep working.
- A verified token proves who the caller is, not what they may do. Permission checks are a separate future feature.

### Signed-in pages

The Next.js server signs in to IAM for the visitor and keeps the tokens in one encrypted cookie that page scripts cannot read.

```text
/sign-in
  -> signIn server action          email code, then IAM's OAuth code flow
  -> session cookie
/account
  -> session cookie                no session: go to /sign-in
  -> /api/auth/refresh             when the access token expired or was refused, then back
  -> GET /api/v1/me                with the access token
```

- Only `features/auth/session.server.ts` reads and writes the cookie. Never pass a token to a client component or write one to a log.
- A page cannot set cookies, so it sends the browser to the refresh handler for new tokens. Add each new signed-in page to the handler's `returnPaths`.
- IAM ends a session when its refresh token is used twice. `refreshSession` lets simultaneous requests share one call, but only within one process. Run a single web instance until sessions move to a shared store.
- Do not show who is signed in from the root layout. Reading the cookie there would render every page on each request.

### Visitor addresses

IAM limits how many emailed codes one visitor can request, but only the Next.js server calls it. The server therefore passes on the visitor's address:

```text
browser -> trusted proxies             each adds the address it was called from to x-forwarded-for
  -> lib/visitor-address.server.ts     counts WEB_TRUSTED_PROXY_HOPS entries from the right
  -> IAM VisitorAddressFilter          accepts X-Visitor-Address only with the web server's credentials
  -> VisitorAddress.of(request)        what controllers pass to the limits
```

- Never read `x-forwarded-for` anywhere else. Entries left of the trusted ones may be typed by the visitor, and Next.js keeps them.
- Change `WEB_TRUSTED_PROXY_HOPS` in the same release that adds or removes a proxy. Too high lets visitors choose their address; too low makes them share the proxy's.
- With no known address, only the per-email and total limits apply.
- Redis only counts code requests. PostgreSQL owns the codes themselves. Do not add Redis to `/readyz`: an outage must not stop token refresh, logout or signing keys.

## 7. AI Retrieval Runtime

The first AI use case is semantic retrieval over the published project catalog:

```text
Next.js vector-search route
  -> server action and vector-search feature API
  -> POST /api/v1/ai/retrievals              public Go API
  -> AI retrieval application service
  -> private runtime HTTP client
  -> POST /internal/v1/retrievals             private Python/FastAPI adapter
  -> retrieval service
  -> embedding-provider port                  Ollama adapter
  -> immutable in-memory vector index
```

The Go API remains the only public backend boundary. It owns transport validation, bounded query and `top_k` policy, request IDs, concurrency, the overall deadline, and safe public error mapping. The `airetrieval` domain has no repository because it owns no table.

The Python runtime owns corpus synchronization through versioned HTTP, deterministic Markdown chunking, embedding-provider communication, vector validation, exact cosine scoring, thresholding, ordering, and atomic index replacement. FastAPI is only its private HTTP adapter; corpus and retrieval behavior remain plain Python objects that can be tested without the framework.

The runtime never connects directly to the resource or IAM databases and is never published to the browser or host network. It indexes only published project responses from the resource API. Model weights are external runtime dependencies and are not downloaded by ordinary development, builds, tests, or CI.

The API starts and serves non-AI routes when AI is disabled or unavailable. The AI runtime becomes ready only after a complete corpus load and index build; requests never observe a partial index. Generated answers, chat history, IAM integration, private CV data, tool calling, and streaming are separate follow-on capabilities.
