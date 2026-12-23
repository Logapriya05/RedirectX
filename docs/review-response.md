# Response to the external review (23 Dec 2026)

An external reviewer (ChatGPT) produced a "provisional" improvement checklist. It says itself that it saw only the
project name and purpose, not the code or the project report, so every item was checked against the repository
here. Result: most items were already done; four were worth adding; a few were skipped on purpose.

## Added in response
| Suggestion | What was done | Evidence |
|---|---|---|
| CSP and other security headers | `Content-Security-Policy` (scripts only from our origin, no framing, no plugins) and `Referrer-Policy: strict-origin-when-cross-origin`, on top of Spring Security's nosniff, `X-Frame-Options: DENY`, no-cache and HSTS-on-HTTPS | `ApiContractIT.browserSecurityHeadersAreSent`; dashboard, report form and Swagger UI loaded in Chromium with the policy and no violations |
| Fail fast on missing secrets | The `prod` profile refuses to start without `JWT_SECRET` and `VISITOR_HASH_SECRET` (dev still starts with random keys and a warning) | `ProductionSecretsCheckTest`; jar started with `prod` and no secrets exits with "Refusing to start in prod: JWT_SECRET, VISITOR_HASH_SECRET not set" |
| Dependency scanning | Dependabot: weekly Maven and npm updates (grouped, max 3 open PRs each), monthly GitHub Actions and Docker base images | `.github/dependabot.yml` |
| Backup / restore drill | Restore procedure and a free branch-based drill written down | docs/deployment.md "Backups and restore". The drill itself needs the owner's Neon login and has not been run |

## Already done before the review
Secure random codes + DB unique constraint + bounded retry + concurrency tests; no check-then-insert; deleted codes
never reused (soft delete); http/https only, no credentials, no self-loops; no server-side fetch of destinations (no
SSRF path); deliberate 302 documented; redirect goes only to the stored destination (no query override); async
analytics with bounded queue and drop metric; privacy (no raw IP/UA, daily HMAC, 90-day retention); owner-scoped
CRUD with 404 and cross-user tests; rate limits and quotas; abuse reports, moderation and audit trail; React escapes
all output and destinations render as text; Flyway + `ddl-auto=validate` and migrations from an empty DB in every test
run; DB outage → controlled 503, no fallback redirect; disable/edit cache invalidation with a version check; request id
and link-level metrics; collision counter; health/readiness; graceful shutdown (Spring Boot 3.4+ default); non-root
container (`USER app`); request timeouts and pool limits; measured benchmarks only; runbook. Details and test names:
docs/completion-matrix.md.

## Skipped, with reasons
| Suggestion | Why not |
|---|---|
| "Don't add Kafka or Redis before measuring a bottleneck" | Fair advice for a product, but the project brief requires them as learning goals. Kafka is optional and off by default; Redis is optional for correctness (the app works when it is down). Both decisions are in DECISIONS.md |
| Email verification, password reset, session revocation, account export/deletion | Outside the brief. Listed in known-limitations as the next auth work |
| Safe interstitial page for flagged links | A disabled link already returns 410 for everyone; an interstitial is a product feature, not a safety gap |
| Destination reputation checks (Safe Browsing etc.) | Needs an external API key and account; listed in known-limitations |
| Click partitioning / streaming at scale | Not justified by measured volume (the reviewer agrees) |
