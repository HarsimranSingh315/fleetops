# Staging hosting comparison (FND-21 Step 1, F-04)

- **Status:** Research for a founder decision. No account was created and nothing was bought.
- **Date:** 5 December 2026.
- **Scope:** FND-21 (#25), Step 1, approved by the founder on 5 Dec 2026.
- **Decisions this informs (all the founder's):** provider and region (F-04), a monthly spend cap for staging, the Auth0 staging plan, and whether to deploy (Step 2).

**All figures are estimates, not quotes.**
- Prices come from the providers' public pages and dated third-party snapshots of their price lists (sources at the end). Microsoft's own price pages fill in prices with scripts, which the research tools can't run, so Azure rates come from such snapshots.
- **Before any approval, re-check every line in the provider's own pricing calculator.**
- USD is converted at **1.42 CAD** (rate in early December 2026). The range below uses 1.38–1.45.
- Taxes are not included.

## 1. The staging shape being priced (the same on every provider)

| Part | Size | Why |
| --- | --- | --- |
| Website (Next.js, `server.mjs`) | 1 always-on container, about 0.25 vCPU / 0.5 GiB | Public, behind the provider's edge only |
| API (Spring Boot) | 1 always-on container, about 0.5 vCPU / 1 GiB | **Private:** reachable only from the website |
| PostgreSQL 17 | Smallest managed burstable size, about 1 vCPU / 1–2 GiB, 10–32 GiB storage | Point-in-time recovery for at least 7 days |
| Container images | GitHub Container Registry (already used by CI) | Free; the same on every provider |
| Logs and alerts | A few GB of logs a month; an outage alert; two alerts on logs containing `AUDIT_WRITE_FAILED` (API and website) | REL-11, and the #25 checklist |
| Uptime check | Website, plus API health through the website | A failure must reach the founder within 5 minutes |
| Data | Synthetic only (CR-26) | |

Not priced here: domain and TLS (about $20–40 CAD a year with any provider, or the free provider subdomain), production, and high availability.

## 2. Monthly estimate (staging, USD and CAD)

| | DigitalOcean (Toronto) | Azure (Canada Central) | AWS (Canada Central, Montréal) |
| --- | --- | --- | --- |
| Website container | $5 (512 MiB shared) | Included in the Container Apps line below | Fargate, both tasks: about $30 (estimate: N. Virginia rate +10%) |
| API container | $12 (1 GiB shared) | **Container Apps, both apps: $16 if idle, up to $54 if always active** (after the monthly free grant) | (included above) |
| Ingress and load balancer | Included | Included | Application Load Balancer about $20–25 (hourly plus usage) |
| Public IPv4 addresses | Included | Included | About $15 (4 × $0.005 an hour: 2 for the load balancer, 2 for the tasks) |
| Private networking (API) | Included (internal-only service) | Included (internal ingress) | Included (security groups); **a NAT gateway instead of public task addresses would add about $35–45** |
| PostgreSQL | $15 (smallest managed plan) | about $13.50 (B1ms) + about $4–5 storage (32 GiB minimum) | about $13 (db.t4g.micro) + about $2.50 storage (20 GiB) |
| PostgreSQL backups and point-in-time recovery | Included (7 days) | Included up to 100% of the provisioned storage | Included up to the database size |
| Logs | **See risk D2** (about $0–5) | First 5 GB a month free per billing account, then about $2–3/GB | About $0.50/GB ingested |
| Alerts and uptime checks | Uptime checks free | Log alert rules, an availability test and notifications: about $2–6 | Alarms, a health check and notifications: about $2–5 |
| **Total, USD** | **about $32–37** | **about $36–80** | **about $83–90** (about $120–135 with a NAT gateway) |
| **Total, CAD at 1.42** | **about $45–53** | **about $51–114** | **about $118–128** |
| Range at 1.38–1.45 | $44–54 | $50–116 | $115–130 |
| Always-on minimum (no traffic at all) | The whole total: flat monthly prices | PostgreSQL and idle containers: about $34 USD (about $48 CAD) | Almost the whole total |
| Depends on traffic | Bandwidth beyond the allowance ($0.02/GiB) | **Whether the containers count as "active"** (a Java service often stays above the 0.01-vCPU idle threshold), log volume, requests beyond 2 million | Load balancer usage, data transfer, log volume |
| Billing currency | USD | Can be billed in CAD | USD |

The engineering plan's working range for staging is **about $30–80 CAD a month**:
- **DigitalOcean** is inside it.
- **Azure** is inside it if the containers mostly count as idle, and above it if they stay active.
- **AWS** is above it, mainly because of the load balancer and public IPv4 charges.

### Auth0 staging tenant: a separate cost line

A pricing summary dated November 2026 says the Auth0 **Free plan has one tenant**, and the dev tenant already uses it. Options:

| Option | Cost | Trade-off |
| --- | --- | --- |
| A. A second free Auth0 account just for staging | $0 | A separate login to manage. Auth0 deletes free tenants inactive for 150 days, so staging must be used or checked regularly |
| B. A paid plan with several tenants | B2C Essentials from $35 USD a month (tenant count to confirm); B2B Essentials from $150 USD a month, with 3 tenants | Simpler admin. Not needed before the pilot |
| C. Auth0 for Startups | One year free, if eligible | Eligibility to check; a renewal date to plan for |

The recommendation in section 5 assumes **A ($0)**. The founder decides.

## 3. Capabilities the #25 checklist depends on

| Check | DigitalOcean | Azure | AWS |
| --- | --- | --- | --- |
| **API reachable only from the website** | Yes: a service with only internal ports isn't internet-accessible. ⚠ A community report says the platform added a public port to such a service: **verify in Step 2** | Yes: "internal" ingress makes an app reachable only from inside its Container Apps environment | Yes, by setup: the API's security group accepts only the website's |
| **Website origin reachable only through the edge** | Yes: App Platform containers have no public address of their own, and Cloudflare sits in front | Yes: with external ingress, the environment's Envoy edge is the only entry | Yes, by setup: the task's security group accepts only the load balancer's |
| **Forwarded address** (sets the `FLEETOPS_TRUSTED_PROXIES` value) | ⚠ **Unclear.** App Platform adds its own `do-connecting-ip` header with the client's address, and reports differ on what `X-Forwarded-For` holds. **Flagged for a deployed test.** It may need a small boundary change to read `do-connecting-ip` instead, but only once it is proven the caller can't set that header | ⚠ **Unclear:** Microsoft's pages differ on whether Envoy overwrites `X-Forwarded-For` or appends to it and provides only the rightmost address. **Flagged for a deployed test.** If it overwrites, 1 proxy; if it appends, still 1 (the rightmost entry), to be confirmed | The load balancer appends the client's address by default (a documented setting), so 1 proxy. Still to be confirmed in the deployed test |
| **Point-in-time recovery** | Yes, within the last 7 days, by restoring or forking into a **new** cluster. ⚠ One source says it is only on higher tiers, while DigitalOcean's limits page states 7 days without a tier: **verify on the smallest plan**. Backups can't be downloaded | Yes, 7 days by default, up to 35 | Yes, up to 35 days |
| **Outage alert within 5 minutes** | Uptime checks with email or Slack alerts (free) | Availability test plus an alert to email, SMS or the Azure mobile app | Route 53 health check or CloudWatch alarm, through email or SMS |
| **Alert on logs containing `AUDIT_WRITE_FAILED`** | ⚠ **Not native** in App Platform alerts. Needs log forwarding (supported) to a service that alerts on content, either DigitalOcean's newer Logs and Traces product (alerting to confirm) or an outside log service: **risk D2** | Yes: a log search alert rule on the Log Analytics workspace | Yes: a CloudWatch Logs metric filter plus an alarm |
| **Deployment effort** (one person) | Low: one app spec for both services; databases attach over a private network | Medium: environment, two apps, PostgreSQL, a workspace, alert rules, role permissions | High: VPC and subnets, security groups, load balancer, two ECS services (ECS Express Mode for the website, plain ECS for the private API), RDS, CloudWatch |
| **Moving away later** | Easy: plain containers and plain PostgreSQL | Easy to medium | Medium |

**Note on AWS:** the engineering plan names **App Runner**, which has accepted no new customers since **30 April 2026**. AWS now recommends **Amazon ECS Express Mode**. That provisions ECS on Fargate with an Application Load Balancer and networking, which is where the load balancer and IPv4 costs above come from.

## 4. Risks to settle in Step 2, before trusting any setting

| ID | Risk | How Step 2 settles it |
| --- | --- | --- |
| D1 | DigitalOcean's internal-only API might get a public port | Deployed test from outside: the API answers nothing |
| D2 | DigitalOcean has no native alert on log content | Choose a log route (DigitalOcean Logs and Traces, or an outside service on a free tier), then provoke `AUDIT_WRITE_FAILED` in the API and the website and time both alerts. **If neither route works at about $0–5 USD a month, Azure is the fallback** |
| D3 | DigitalOcean forwarded-address headers | Deployed test: forged `X-Forwarded-For` and `do-connecting-ip` from outside must not move the rate-limit bucket. Only then set `FLEETOPS_TRUSTED_PROXIES`, or change the boundary to read `do-connecting-ip`, as a reviewed code change |
| D4 | DigitalOcean point-in-time recovery on the smallest plan | Fork staging to a chosen time and compare counts. That is also a #25 check |
| Z1 | Azure: Envoy overwrites or appends `X-Forwarded-For` | Same deployed forged-header test before choosing the proxy count |
| Z2 | Azure: Java containers counting as "active" | Watch the first month's meter. A dedicated plan or a smaller CPU allocation are the levers |
| A1 | AWS: cost above the working range | Only a factor if AWS is chosen |

## 5. Recommendation

**DigitalOcean, Toronto, for staging**, at about **$45–53 CAD a month** plus Auth0 option A ($0), and **two conditions**:
1. **D2 (alerting on log content)** and **D3 (forwarded address)** are settled by deployed tests in Step 2 before staging is used.
2. **If D2 can't be met cheaply, switch to Azure Canada Central.** Its native log alerts and CAD billing make it the strongest runner-up. Its cost depends on idle versus active containers (about $51–114 CAD).

AWS is not recommended for staging. It costs about twice as much (about $118–128 CAD, mostly load balancer and IPv4 charges) and is the most work for one person. It could make sense later, if a customer requires it.

**Suggested monthly cap** for the founder to approve or change: **$75 CAD**, with a billing alert at $60. That leaves room for a few GB of logs and traffic above the estimate, without passing the plan's $80 CAD ceiling.

Production (after the pilot gates) is a separate decision. It needs a larger database, longer point-in-time recovery (REL-06: under 1 hour of data loss by v1.0) and probably a paid Auth0 plan.

## Sources (read on 5 December 2026)

- DigitalOcean App Platform pricing: https://docs.digitalocean.com/products/app-platform/details/pricing
- DigitalOcean pricing (Databases from $15/month, Uptime $0, Logs and Traces $0.50/GB): https://digitalocean.com/pricing
- DigitalOcean internal-only services: https://docs.digitalocean.com/products/app-platform/how-to/manage-internal-routing and https://docs.digitalocean.com/notes/2020/app-platform-internal-services
- Report of a public port added to an internal service: https://www.digitalocean.com/community/questions/bug-app-platform-adds-unnecessary-http-port-8080-to-internal-services
- DigitalOcean PostgreSQL backups and point-in-time recovery: https://docs.digitalocean.com/products/databases/postgresql/how-to/restore-from-backups/ , https://docs.digitalocean.com/products/databases/postgresql/details/limits/ , https://docs.digitalocean.com/products/databases/postgresql/how-to/fork-clusters/
- DigitalOcean client address header: https://docs.digitalocean.com/support/where-can-i-find-the-client-ip-address-of-a-request-connecting-to-my-app/ and https://digitalocean.com/community/questions/how-to-send-the-correct-ip-address-from-my-nextjs-app-on-app-platform
- Azure Container Apps billing and free grant: https://learn.microsoft.com/azure/container-apps/billing ; per-second rates: https://techcommunity.microsoft.com/blog/appsonazureblog/understanding-idle-usage-in-azure-container-apps/4419197 and https://www.devzero.io/blog/azure-container-apps-pricing
- Azure Container Apps ingress and headers: https://learn.microsoft.com/azure/container-apps/ingress-overview , https://learn.microsoft.com/en-us/azure/container-apps/network-proxy , https://learn.microsoft.com/da-dk/azure/container-apps/ingress
- Azure PostgreSQL B1ms in Canada Central (US$0.0185/hour): https://sparecores.com/database/azure/Standard_B1ms and https://www.bytebase.com/dbcost/azure-flexible/instance/B1ms/ ; backups: https://learn.microsoft.com/azure/postgresql/flexible-server/concepts-backup-restore
- AWS App Runner availability change: https://docs.aws.amazon.com/apprunner/latest/dg/apprunner-availability-change.html ; AWS decision guide: https://docs.aws.amazon.com/decision-guides/latest/decision-guides/modern-apps-strategy-on-aws-how-to-choose.html
- AWS Fargate rates (N. Virginia): https://aws.amazon.com/fargate/pricing/ and https://cloudpricecheck-com.pages.dev/aws/fargate-pricing ; RDS db.t4g.micro in Canada Central: https://www.bytebase.com/dbcost/rds/instance/db.t4g.micro/
- Auth0 pricing and tenant limits: https://www.auth0.com/pricing , https://ssojet.com/blog/auth0-free-tier-limits , https://auth0.com/blog/seven-architectural-readiness-checks-before-production-launch
- Exchange rate (1 USD = 1.424 CAD, 3 Dec 2026): https://www.ofx.com/en-nz/exchange-rates/usd-to-cad
