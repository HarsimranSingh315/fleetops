# Provisioning a carrier organization (operator procedure)

Applies to every environment. Founder decision of 4 Dec 2026 (#63); ADR-0005 decision 12.
**Synthetic data only** until the design partner's written authorization (AGENTS.md section 8).

## What it does

`fleetops.provision_organization(slug, name, issuer, subject, owner_email, owner_name)` creates, in one
transaction:

1. the organization (new random UUID, unique slug);
2. the owner's FleetOps account and identity link, **unless** that Auth0 identity (issuer + subject)
   already has an account, in which case that account becomes the owner (email and name are ignored);
3. the owner membership with the `owner` role;
4. a row in `fleetops.provisioning_record` (operator login, time, slug, organization, owner, outcome).

Any failure (duplicate slug, the email belonging to another account, a disabled owner account) rolls
everything back. Accounts are **never** linked by email.

To suspend, reactivate or close an organization later, see
[organization-status.md](organization-status.md).

## Who can run it

- Only the `fleetops_operator` role (and the database administrator) can execute it. The API
  (`fleetops_app`), reporting (`fleetops_readonly`) and website (`fleetops_web`, ID-2) roles cannot.
  `ProvisioningTest` checks this.
- `fleetops_operator` cannot log in. Give it to a named person's own database login:
  `GRANT fleetops_operator TO <operator_login>;` (administrator, once). Locally the Docker administrator
  uses it through `SET ROLE`, which the script does for you.
- There is no HTTP endpoint and there will be none before self-service onboarding is designed.

## Steps

1. In Auth0 (the right tenant for the environment), find the owner: **User Management → Users → the user →
   `user_id`**. That is the subject (for example `auth0|65f…`). The issuer is `https://<tenant-domain>/`.
2. Run, with database administrator access to that environment:

   ```
   bash scripts/provision-organization.sh <slug> "<Organization name>" <issuer> <subject> <owner-email> "<Owner name>"
   ```

   Locally this uses the Docker database. Elsewhere set `FLEETOPS_DB_ADMIN_PSQL` to a `psql` command for
   that database.
3. The script prints the new organization ID, or "Provisioning failed. Nothing was created." with the
   reason. Failures are recorded too.
4. Tell the owner to sign in. They see the organization in their organization list.

## Records

Until the audit log exists (FND-16), the record is `fleetops.provisioning_record`, readable only by the
database administrator:

```
SELECT created_at, operator, slug, outcome, organization_id, owner_user_id, detail
FROM fleetops.provisioning_record ORDER BY created_at DESC;
```

When FND-16 arrives, provisioning also writes to the audit log.

## Recovery

| Situation | What to do |
| --- | --- |
| Script failed | Nothing was created. Fix the cause (slug in use, wrong identity, owner disabled) and run again |
| Wrong owner provisioned | Don't delete rows by hand. Add the right owner (invitations, ID-3), then remove the wrong membership (FND-13); until those exist, ask Claude to prepare a reviewed, one-off script |
| Wrong slug or name | Organization settings screen (FND-19); until then a reviewed, one-off script |
| Organization created by mistake | Close it (FND-14 lifecycle); closed organizations are refused everywhere |
