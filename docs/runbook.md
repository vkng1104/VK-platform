# IAM runbook: signing keys and OAuth clients

How to operate the keys behind IAM access tokens, and the clients that may ask for them. Applies from migration V12 onwards.

## Which procedure do I need?

| Situation | Go to |
|---|---|
| The RSA signing key leaked, or might have | [Compromise](#compromise-a-signing-key) |
| The AES protection key leaked | [AES key leaked](#aes-key-leaked) |
| Routine change of the AES protection key | [Update the AES key](#update-the-aes-key) |
| Routine change of the RSA signing key | [Rotate](#rotate-the-signing-key) |
| New environment, or first deploy of V10 | [Bootstrap](#bootstrap), then [register the OAuth clients](#register-the-oauth-clients) |
| First deploy of V11, or a changed redirect URI, token lifetime or scope | [Register the OAuth clients](#register-the-oauth-clients) |
| `/readyz` fails because of the signing key or the OAuth clients | [Troubleshooting](#troubleshooting) |
| Your own machine | [Local development](#local-development) |

## The two keys

| | RSA signing key | AES protection key |
|---|---|---|
| Purpose | Signs access tokens | Encrypts the RSA private keys in the database |
| Stored in | `iam_session.signing_keys` | `IAM_SIGNING_KEY_PROTECTION_KEYS` (env or secret manager) |
| Changed by | `rotate-signing-key`, `compromise-signing-key` | You change env, then run `reencrypt-signing-keys` |

An RSA key moves `ACTIVE` → `RETIRING` → `RETIRED`, or to `COMPROMISED`. Tokens are accepted only if their key is `ACTIVE`, or `RETIRING` and still before `publish_until`.

## Run an operation

There is no HTTP endpoint. Start one temporary IAM container; the running pods stay up and see the result on their next database lookup.

The container needs the **same image, database and env as the running pods**. Below, `iam.env` holds that env and `<iam-image>` is the deployed image. Do not send user traffic to it. `iam.env` contains secrets: never commit it, and delete it afterwards.

```bash
docker run --name iam-operator --env-file iam.env \
  -e IAM_SIGNING_KEY_RETIREMENT_ENABLED=false \
  -e IAM_OPERATOR_OPERATION=rotate-signing-key \
  -e IAM_OPERATOR_ACTOR=<your-name> \
  -e IAM_OPERATOR_OPERATION_ID=rotate-2026-12-26-1 \
  <iam-image>
```

1. Wait for `Completed explicit IAM operation` in the log. If startup fails instead, nothing was changed.
2. The container **does not exit by itself**. Stop it, then remove it:

```bash
docker rm -f iam-operator
```

| Operation | Extra env |
|---|---|
| `bootstrap-signing-key` | `IAM_OAUTH_SIGNING_KEY_ID`, `IAM_OAUTH_SIGNING_PRIVATE_KEY_PKCS8_BASE64`, `IAM_OAUTH_SIGNING_PUBLIC_KEY_X509_BASE64` |
| `rotate-signing-key` | None |
| `compromise-signing-key` | `IAM_OPERATOR_KEY_ID` |
| `reencrypt-signing-keys` | `IAM_OPERATOR_BATCH_SIZE` (optional, 1–1000, default 100) |
| `retire-signing-keys` | None. A scheduled job already does this every 5 minutes |
| `reconcile-oauth-clients` | `IAM_BFF_CLIENT_SECRET` and `IAM_SERVICE_CLIENT_SECRET`, used only the first time |
| `rotate-oauth-client-secret` | `IAM_OPERATOR_CLIENT_ID`, `IAM_OPERATOR_CLIENT_SECRET`, `IAM_OPERATOR_CLIENT_SECRET_EXPIRES_AT` (optional) |

**Operation IDs.** Use a new ID for each new action. Reuse an ID only to retry the same action: it returns the first result and changes nothing. Using it for a different action fails with `operator operation ID is already in use`. A replay shows the original result even if the key has since changed. Use the state query below for current status. An explicit `retire-signing-keys` that returns zero also consumes its ID. Empty scheduler polls leave no ledger entry.

## Check the state

```sql
SELECT id, status, protection_key_version, activated_at, publish_until, compromised_at
FROM iam_session.signing_keys
ORDER BY activated_at;
```

```sql
SELECT occurred_at, event_type, key_id, actor_id, operation_id
FROM iam_session.signing_key_events
ORDER BY occurred_at DESC
LIMIT 20;
```

`GET /oauth2/jwks` lists the keys other services may trust. `GET /readyz` returns `ready` when the active key can be used.

## Compromise a signing key

Use this when an RSA private key leaked. Whoever has it can create a valid token for any user. `rotate-signing-key` is not enough, because it keeps trusting the old key until `publish_until`.

1. Find the leaked key's ID with the first query above. If you don't know which key leaked, treat every `ACTIVE` and `RETIRING` key as leaked. `RETIRED` keys are already untrusted.
2. Run `compromise-signing-key` with `IAM_OPERATOR_KEY_ID=<key-id>`. If several keys leaked, run it once per key, with a new operation ID each time. Do the `ACTIVE` one first.
3. Check that:
   - the key is `COMPROMISED`, and exactly one key is `ACTIVE`;
   - `/oauth2/jwks` no longer lists the leaked `kid`;
   - `/readyz` returns `ready`.
4. Services that cache JWKS may trust the leaked key until their cache expires. To close that gap now, restart them or clear their cache.
5. Find out how it leaked. If the database and the AES key were both exposed, follow [AES key leaked](#aes-key-leaked) too.

**What users see:** access tokens signed by that key get a 401. Refresh tokens still work, so a client that refreshes gets a token signed by the new key.

**This does not** revoke sessions or refresh tokens, or undo anything done with forged tokens. It cannot be reversed.

## Update the AES key

Users and other services notice nothing. Use separate deploys so that no pod meets a row it cannot decrypt, and don't run other key operations until you finish.

1. Generate a 32-byte key and store it in the secret manager:

```bash
openssl rand -base64 32
```

2. **Deploy 1: add v2, keep using v1.** Wait until every pod has it.

```dotenv
IAM_SIGNING_KEY_PROTECTION_KEYS=v1=<old-key>,v2=<new-key>
IAM_SIGNING_KEY_PROTECTION_VERSION=v1
```

3. **Deploy 2: switch to v2.** Wait until every pod has it.

```dotenv
IAM_SIGNING_KEY_PROTECTION_VERSION=v2
```

4. Run `reencrypt-signing-keys` with this new env. The log shows how many rows changed. Repeat with a **new operation ID** until this returns no rows:

```sql
SELECT id, status, protection_key_version
FROM iam_session.signing_keys
WHERE protection_key_version <> 'v2';
```

5. **Deploy 3: remove v1.** Only do this once step 4 returns no rows, otherwise IAM can lose access to its active key.

```dotenv
IAM_SIGNING_KEY_PROTECTION_KEYS=v2=<new-key>
```

6. Check that `/readyz` returns `ready`. Keep v1 in the secret manager for as long as you keep database backups that use it.

### AES key leaked

If the database may have leaked as well, the attacker can already decrypt the RSA keys, so re-encrypting alone does not help.

1. If the database may have leaked, [compromise](#compromise-a-signing-key) every `ACTIVE` and `RETIRING` key now.
2. Follow [Update the AES key](#update-the-aes-key).
3. If the attacker may still have been able to read the database during step 2, first cut off that access, then compromise the `ACTIVE` key again. The replacement from step 1 was encrypted with the leaked AES key.

## Rotate the signing key

Nothing rotates keys automatically.

1. Run `rotate-signing-key`.
2. Check that the new key is `ACTIVE`, the old one is `RETIRING`, and `/oauth2/jwks` lists both.
3. No cleanup is needed. The old key leaves JWKS at `publish_until` (access-token TTL + `IAM_SIGNING_KEY_PUBLICATION_SAFETY_OVERLAP`, 6 minutes by default), and the scheduled job then marks it `RETIRED`.

**Known limit:** the new key signs immediately. A service that caches JWKS and does not refetch on an unknown `kid` rejects new tokens until its cache expires.

## Bootstrap

Run once per environment. It copies an RSA key pair from env into the database, encrypted. If an `ACTIVE` key already exists, it changes nothing.

1. Set the AES key first: `IAM_SIGNING_KEY_PROTECTION_KEYS=v1=<key>` and `IAM_SIGNING_KEY_PROTECTION_VERSION=v1`.
2. Choose the RSA pair:
   - **Existing environment:** use the current `IAM_OAUTH_SIGNING_*` values unchanged, so issued tokens keep working.
   - **New environment:** generate a pair, and pick any key ID.

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out signing.pem
```

```bash
openssl pkcs8 -topk8 -nocrypt -in signing.pem -outform DER | base64 | tr -d '\n'
```

```bash
openssl pkey -in signing.pem -pubout -outform DER | base64 | tr -d '\n'
```

3. Run `bootstrap-signing-key`.
4. Remove the `IAM_OAUTH_SIGNING_*` values from env, and delete `signing.pem`.
5. [Register the OAuth clients](#register-the-oauth-clients). `/readyz` stays down until both steps are done.

## Register the OAuth clients

IAM issues tokens only to clients stored in its database: the website (`IAM_BFF_CLIENT_ID`) and the API service (`IAM_SERVICE_CLIENT_ID`). Run this once per environment, and again after changing their redirect URI, token lifetimes or scopes.

1. For a new environment, generate two different secrets and set them as `IAM_BFF_CLIENT_SECRET` and `IAM_SERVICE_CLIENT_SECRET`. Use 32 to 72 characters: bcrypt refuses anything longer.

```bash
openssl rand -hex 32
```

2. Run `reconcile-oauth-clients`, then check that `/readyz` returns `ready`.

Changing a secret in env later does not change the stored one. Use `rotate-oauth-client-secret` for that.

## Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| `/readyz` fails and there is no `ACTIVE` row | Never bootstrapped, or the wrong database | Check the database URL **first**, then bootstrap |
| `/readyz` fails and there is an `ACTIVE` row | Its `protection_key_version` is missing from env, or the AES value is wrong | Put the correct AES key back under that version |
| `current signing-key protection version has no configured key` | `PROTECTION_VERSION` names a key that is not in `PROTECTION_KEYS` | Fix the env |
| `signing-key protection key must contain exactly 32 bytes` | Wrong AES key length | Generate it with `openssl rand -base64 32` |
| `operator operation ID is already in use` | The ID was used for a different action, actor, key or batch size | Use a new ID |
| `signing key was not found` | Wrong `IAM_OPERATOR_KEY_ID` | Copy the ID from the query above |
| `/readyz` fails with `IAM OAuth clients are not ready` in the log | The clients are missing, differ from env, or a secret expired | [Register the OAuth clients](#register-the-oauth-clients), or rotate the expired secret |
| `/oauth2/token` answers `invalid_client` | The caller's secret is not the stored one | Put the right secret in the caller's env, or run `rotate-oauth-client-secret` |
| IAM does not start with `IAM_SESSION_ENABLED=true` and names `PasswordlessIdentityOperations` | Login needs email, and `EMAIL_PROVIDER` is not `gmail` | Configure email first |

## Local development

`make iam-setup` does both first-time steps and turns login on. It needs the Gmail values from "Email OTP verification" in the README. It keeps any secret already in `.env`, and never prints one.

- Run it again after `make dev-reset`, which empties the database. The stack can stay up.
- If you replace `.env` but keep the database, IAM can no longer read its signing key. Run `make dev-reset` first.
- To turn login off, set `IAM_SESSION_ENABLED` and `IAM_OAUTH_ENABLED` to `false`.

Other operations use the same service. Press Ctrl+C after the `Completed` line:

```bash
docker compose run --build --rm -e IAM_OPERATOR_OPERATION=rotate-signing-key -e IAM_OPERATOR_ACTOR=<your-name> -e IAM_OPERATOR_OPERATION_ID=rotate-1 iam-operator
```
