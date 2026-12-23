# Free-tier deployment (portfolio demo)

Total cost: **$0**. All three services below have free plans. I didn't confirm whether sign-up asks for a card, so if a provider asks for payment details, stop and decide before entering them. The free-tier limits were checked on 2026-12-21 and can change, so check each provider's pricing page before you sign up.

| Piece | Where | Free-tier facts that matter here |
|---|---|---|
| App (API + dashboard in one Docker image) | Render free web service | 512 MB RAM, 0.1 CPU. Sleeps after 15 min without traffic. 750 instance hours a month per workspace. ([docs](https://render.com/docs/free)) |
| Redis (cache, rate limits) | Render free Key Value | 25 MB, in memory only: data is lost on restart. That's fine for a cache. |
| PostgreSQL | Neon free plan | 1 GB storage, 100 CU-hours a month, sleeps after 5 min idle. ([docs](https://neon.com/docs/introduction/free-plan)) |

Why Neon and not Render Postgres: Render's free database is **deleted 30 days after creation**, while Neon's free database does not expire.

Kafka is not deployed. The app uses the in-process analytics transport (`app.analytics.transport=local`), with the same outbox guarantees (ADR-008).

## What's in the repo

- `Dockerfile`: a three-stage build (React build → Maven package → JRE runtime). The dashboard is bundled into the jar, so the API and UI share one URL, and no CORS setup or second host is needed.
- `render.yaml`: a Render Blueprint that creates the web service and the Key Value instance and wires `REDIS_URL` between them. It also generates `JWT_SECRET` and `VISITOR_HASH_SECRET`.
- `src/main/resources/application-prod.yml`: the `prod` profile, which the image activates:
  - reads `PORT` from Render;
  - uses a 5-connection DB pool;
  - takes the client IP from `X-Forwarded-For` only when it comes from a private-range proxy;
  - exposes only `/actuator/health`, with no metrics publicly;
  - keeps Redis out of the health check, because the app works without Redis;
  - builds short links from `RENDER_EXTERNAL_URL`.
- CI job `docker-image` builds the same image on every PR.

## Steps (about 15 minutes)

You create the accounts and paste the connection values into the provider dashboards yourself. Never paste them into chat or commit them.

1. **Neon**
   1. Sign up at neon.com and create a project. Pick the region closest to Singapore (AWS `ap-southeast-1`), which is where `render.yaml` puts the app.
   2. Open *Connect*, choose the **Java/JDBC** format, and note three values:
      - `DB_URL` = `jdbc:postgresql://<host>/<database>?sslmode=require`
      - `DB_USERNAME`
      - `DB_PASSWORD`
   3. Use the direct (non-pooled) host. Flyway migrations need session features that PgBouncer's transaction mode breaks.
2. **Render**
   1. Sign up at render.com with GitHub and allow it to access the `RedirectX` repo.
   2. Go to *New → Blueprint*, pick the repo, and use branch `main` once the PRs are merged.
   3. Render reads `render.yaml` and asks for `DB_URL`, `DB_USERNAME` and `DB_PASSWORD`. Paste the Neon values there.
   4. Click *Apply*. The first build takes about 5–10 minutes.
3. **Check it**
   1. Open `https://redirectx-<something>.onrender.com`, register, and create a link. The short link uses the same host.
   2. Run the smoke test against it: `scripts/smoke-test.sh https://redirectx-<something>.onrender.com` (Git Bash works).
4. **Make yourself admin.** In the Neon SQL editor run `UPDATE users SET role = 'ADMIN' WHERE email = '<you>';`, then sign out and back in.

Render redeploys on every push to `main`.

## What to expect (measured locally, not on Render)

I ran the production jar with the `prod` profile in a container limited to **512 MB and 0.1 CPU**, matching the free plan:

- **Startup:** 139 s for Spring to start, and about 154 s until the health check passed. 0.1 CPU is slow for JVM startup.
  - So the **first visit after the app has slept takes about 2–3 minutes**. Neon waking up adds a few seconds.
  - For an interview, open the URL a few minutes beforehand.
- **Memory:** 274 MB used after the smoke test.
- **Smoke test:** 13/13 passed (27 s).
- **Behaviour:**
  - Dashboard served from `/`.
  - `/actuator/prometheus` returns 404.
  - Health stays `UP` with Redis stopped.
  - Short links use the external URL.

Real Render numbers may differ. Render can burst above 0.1 CPU, and network latency to Neon is added. I haven't measured on Render yet.

Free-tier limitations are listed in `docs/known-limitations.md`.

## Backups and restore

- **What needs a backup:** only PostgreSQL (Neon). Redis is a cache and refills from PostgreSQL; Kafka is not used
  in the hosted demo.
- **How:** Neon keeps a *history window* for every project and can restore a branch to any moment inside it, or
  create a new branch from a past point to inspect it first (Neon console → Branches → Restore). The window length
  depends on the plan; check it under the project's settings.
- **Drill (free, does not touch production):** in the Neon console create a branch from a point a few minutes ago,
  point a local run at that branch's connection string (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD` in `.env`), start the
  app, and check that `GET /api/v1/links` returns the expected links. Delete the branch afterwards.
  This drill has **not** been run yet; it needs the owner's Neon login.
- **Schema:** Flyway migrations rebuild the schema on an empty database; every integration test run proves that.
- **Data retention:** raw click rows are deleted after 90 days (aggregates kept); outbox rows 24 h after publishing.

## Rolling back or removing

- **Roll back:** in Render, open the service, then *Events*, and redeploy an older commit.
- **Remove:** delete the Blueprint's services in Render and the project in Neon. Both are free, so nothing keeps billing.
