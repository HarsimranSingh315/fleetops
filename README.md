# FleetOps (working name)

A transportation management system (TMS) for small and medium Canada–US trucking carriers: dispatch,
driver operations, customer support, documents, invoicing, factoring and driver settlements in one
multi-tenant cloud product.

> **Status:** engineering foundation (bootstrap phase B2: running skeleton). No product features yet. See
> [`PROJECT_STATUS.md`](PROJECT_STATUS.md) for what is done and what is next.

## Start here

| If you are… | Read |
| --- | --- |
| Any contributor, human or AI | [`AGENTS.md`](AGENTS.md) — the rules, session rituals and definition of done |
| Making a change | [`CONTRIBUTING.md`](CONTRIBUTING.md) — branches, commits, pull requests, migrations |
| Looking for requirements | [`docs/requirements/`](docs/requirements/) — SRS v2.4, change requests, traceability |
| Looking for technical decisions | [`docs/adr/`](docs/adr/) |
| Reporting a security problem | [`SECURITY.md`](SECURITY.md) |

## Repository layout

```text
services/api/          Spring Boot API (Java 21, Maven wrapper included)
apps/web/              Next.js web app (Node 24)
infrastructure/local/  Docker Compose for local PostgreSQL and Mailpit
docs/requirements/     SRS v2.4 (frozen), change requests and G0/v0.1 plan, traceability.csv
docs/adr/              architecture decision records
docs/engineering/      approved engineering environment and collaboration plan
docs/discovery/        redacted customer-discovery notes only
scripts/               make doctor, db-reset, traceability check
.github/               CI workflows, issue and pull request templates, Dependabot
```

## Run it on your Mac

You need Java 21, Node 24, Docker Desktop (running) and Git. `make doctor` checks them and tells you
how to fix anything missing.

First time only:

```
git clone https://github.com/HarsimranSingh315/fleetops.git
```
```
cd fleetops
```
```
make env
```

Then open `.env` and change the four `..._PASSWORD` values to your own, and check everything:

```
make doctor
```

Every day, in three Terminal tabs:

```
make up
```
```
make api
```
```
make web
```

Open http://localhost:3000. The status page should say **API: Up** and **Database: Up**.

`make up` also creates the three database roles (ADR-0004): the API logs in as `fleetops_app`,
migrations as `fleetops_owner`. **If your `.env` is from before 4 Dec 2026** (it has
`FLEETOPS_DB_USER=fleetops`), recreate it once; this deletes only local test data:

```
mv .env .env.old
```
```
make env
```
```
make db-reset
```
Emails the app sends appear at http://localhost:8025 (nothing is really sent).

| Command | What it does |
| --- | --- |
| `make help` | Lists every command |
| `make down` | Stops PostgreSQL and Mailpit (your data is kept) |
| `make test` | Backend tests (real PostgreSQL in Docker) and web lint, types and build |
| `make check` | `make test` plus the repository checks CI runs |
| `make db-reset` | Deletes and recreates the **local** database; asks you to type `reset` |

### Working in VS Code

Open the project (the `code` command comes with VS Code):

```
code ~/Projects/fleetops
```

Accept **Install** when VS Code offers the recommended extensions (Java, Spring Boot, ESLint,
Tailwind, Playwright, Containers). Then use **Terminal → Run Task…**:

| Task | Does |
| --- | --- |
| FleetOps: start everything | Database, then API, then web app, each in its own terminal panel |
| FleetOps: start database (make up) | Only PostgreSQL, Mailpit and ClamAV |
| FleetOps: stop database (make down) | Stops them (data is kept) |
| FleetOps: check setup (make doctor) | Checks your tools |

To pause the code and inspect it, open **Run and Debug** (Cmd+Shift+D) and choose
**Debug API (Spring Boot, dev profile)** or **Debug web (Next.js dev server)**. Stop any API already
running on port 8080 first. The Terminal commands above keep working exactly the same.

### Sign-in (Auth0) and the first organization

The API checks Auth0 access tokens (ADR-0005). Until your Auth0 development tenant exists, leave
`FLEETOPS_AUTH_ISSUER` empty: the API starts, health works, and every signed-in route answers 401.
New `.env` lines come from `.env.example` (copy the three `FLEETOPS_AUTH_*`/`FLEETOPS_ENVIRONMENT` lines
into your `.env`).

Carriers (organizations) and their first owner are created by the operator script (no web page does
this; synthetic data only until written authorization). Full procedure:
`docs/engineering/operations/provisioning.md`.

```
bash scripts/provision-organization.sh demo-carrier "Demo Carrier" https://YOUR-TENANT/ "auth0|YOUR-USER-ID" you@example.com "Your Name"
```

**Try the first workflow (WF-01, #81).** Synthetic data only. After `git pull`, restart `make api` (it
adds the order and load tables) and `make web`, then:

1. Open http://localhost:3000/dispatch, sign in, and choose your organization at the top.
2. Click **New order**. Enter a made-up reference (for example `SYN-1001`), a pickup and a delivery location,
   and click **Save order**. The board shows the load as *Planned*, with both stops.
3. To check that another company can't see it: create a second synthetic login in the Auth0 dev tenant
   (User Management → Users), provision a second organization for it with the script above (another slug
   and name), and sign in as that person in a private window. Their board says "No loads yet".

Owners, administrators and dispatchers can create orders; managers, support and accounting only see the
board (`docs/engineering/permission-matrix.md`).

**Try workflow 2: assign a driver and a truck (WF-02, #87).** After `git pull`, run `make up` once (it adds
the `btree_gist` database extension), then restart `make api` and `make web`. Add a synthetic fleet to your
organization (use its slug):

```
bash scripts/seed-synthetic-fleet.sh demo-carrier
```

That adds drivers "Synthetic Driver A/B/C" and trucks S-101 to S-103, with S-103 out of service tomorrow
08:00–12:00. On the board, click **Assign resources** on a planned load, pick a start and an end (in the
organization's time zone, America/Edmonton by default), click **Check availability**, choose a driver and a
truck, and click **Save assignment**. Try a second load in an overlapping window: the busy truck shows its
reason and can't be chosen.

Times are shown with their UTC offset, for example "Dec 16, 10:00–14:00 (UTC-06:00)". Alberta Time is
UTC-06:00 all year since November 2026. If an Edmonton time shows "(UTC-07:00)" for a date after that, your
JDK's time-zone rules are older than the change. Check with:

```
echo 'System.out.println(java.time.ZoneId.of("America/Edmonton").getRules().getOffset(java.time.Instant.parse("2026-12-16T17:00:00Z")))' | jshell -q
```

It should print `-06:00`. If not, update the JDK (for example `brew upgrade temurin@21`).

**Try workflow 3: dispatch and record delivery (WF-03 slice A, #91).** After `git pull`, restart `make api` and
`make web`. On the board, an assigned load shows **Dispatch** in the "Next step" column. After dispatching,
the next step says what to record: **Record arrival at stop 1 (pickup)**, then the departure, then the
delivery stop. Enter when each one happened (your organization's time, not in the future, not before the
previous event). The load becomes *In transit* after the pickup departure and *Delivered* after the
delivery departure.

**Try proof of delivery (WF-03 slice B, #91).** After `git pull`, run `make up` (it starts the virus scanner,
ClamAV; the first start downloads about 400 MB and takes a minute or two), then restart `make api` and
`make web`. A delivered load shows **POD missing** and **Add POD**. Choose a PDF, JPEG or PNG (up to 20 MB)
and click **Upload POD**: FleetOps scans it for viruses, checks its type from its content, and saves it as
version 1. The board then shows **POD received** with a **Download** link; a new file becomes version 2 and
version 1 stays. Use made-up documents only. Files are kept in the `.data/documents` folder of the project
(not in Git). If ClamAV isn't running, uploads are refused and nothing is saved. To see a blocked file, save
the standard EICAR anti-virus test text (from eicar.org) as a file and upload it.

**Website sign-in (ID-2).** The website keeps sessions in PostgreSQL (ADR-0018), so it needs its own
database role and keys. Copy the new lines from `.env.example` into your `.env` (`FLEETOPS_WEB_DB_PASSWORD`,
`FLEETOPS_AUTH_JWK_SET_URI`, the `AUTH0_*` lines, `WEB_SESSION_ENCRYPTION_KEY`, `APP_BASE_URL`), then run
`make up` again so the `fleetops_web` role gets its password, `make api` so the session table is created,
then `make web` (restart it if it was running) so the website reads the new values.
Make each key with `openssl rand -hex 32`; `AUTH0_SECRET` and `WEB_SESSION_ENCRYPTION_KEY` must differ.
`make web` and `make test` reinstall the website's packages by themselves when `package-lock.json` changed
(for example after `git pull`).

Auth0 settings for the dev tenant:

- **Application** (Regular Web Application): Allowed Callback URL `http://localhost:3000/auth/callback`,
  Allowed Logout URL `http://localhost:3000`, grant types Authorization Code and Refresh Token.
- **API** (Applications → APIs → Settings): Identifier = `AUTH0_AUDIENCE` = `FLEETOPS_AUTH_AUDIENCE`;
  JWT Profile **RFC 9068** (the API refuses Auth0's own format); signing **RS256**; JSON Web Encryption off;
  token lifetime **900** s; RBAC off (roles live in FleetOps); Allow Skipping User Consent on; **Allow Offline
  Access** on; Application Access Policy: User-delegated **Per-app authorization**, with the website
  application authorized on the Application Access tab; Client Access **No apps allowed**.
- `FLEETOPS_AUTH_ISSUER` is `https://<AUTH0_DOMAIN>/`, with the slash at the end.

Use Chrome or Firefox locally (the session cookie is `Secure`, which they allow on `http://localhost`).

**Invitations (ID-3).** Owners and admins invite people from the Account page (select the organization
first). Locally the email goes to Mailpit: open `http://localhost:8025`. The email's link opens
`/invitations/accept`; a person without a login clicks "Set up my login", chooses a password on Auth0's page,
comes back and signs in, then accepts. "Set up my login" needs the machine-to-machine app in `.env`
(`FLEETOPS_AUTH0_MGMT_CLIENT_ID` and `_SECRET`; issue #17, step 0). The invitation link works once and
expires in 7 days; the set-password link expires in 1 hour. Restart `make api` after changing `.env`.

**Sign-in troubleshooting.** The Auth0 error page says little; **Auth0 → Monitoring → Logs** gives the
reason. "Client ... is not authorized to access resource server": authorize the application on the API's
Application Access tab. Signed in but the account page says "FleetOps couldn't confirm your sign-in": the
API refused the token; check the JWT Profile (RFC 9068), the issuer and audience lines, and that your
computer's clock is set automatically (a clock an hour off makes every new 15-minute token look expired).
Restart `make api` after changing `.env`. If `http://localhost:3000` shows another program (for example a Grafana
container from another project), stop that program first: both can listen on port 3000 at once, and the
browser then reaches either one.

**If something goes wrong:** run `make doctor` first. The status page also says which part is down
and what to start. Port 5432 already in use usually means another PostgreSQL is running on your Mac
(stop it, or change the port in `infrastructure/local/compose.yaml`).

## Technology baseline

Java 21 · Spring Boot (modular monolith) · PostgreSQL + Flyway · Next.js + React + TypeScript ·
Tailwind · Docker Compose (local) · GitHub Actions · JUnit, Mockito, Testcontainers, REST Assured,
Playwright. See `docs/adr/README.md`.

## Ownership

Private and proprietary. © 2026 Harsimran Singh. All rights reserved. No licence is granted to use,
copy or distribute this code.
