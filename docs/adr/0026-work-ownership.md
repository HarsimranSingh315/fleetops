# ADR-0026: Work ownership — default load owner and per-item assignment

- **Status:** Accepted in direction (founder decisions on #153, 12 Dec 2026); synthetic development; carrier validation pending
- **Issue:** #153, tracker #94

## Decision

1. **Who is responsible**, in this order: the item's explicit assignment (for a problem without one, the problem's
   responsible person), else the load's default owner, else the roles that can resolve it. The action-required list
   says which applied (`responsibleBasis`).
2. **Keys.** Assignments are stored by the action-required item ID, which is stable: `CODE:load`,
   `REQUIRED_DOCUMENT_MISSING:load:type`, or `PROBLEM:problem` (the same whether or not the problem holds billing).
   A blocker that goes away and comes back keeps its assignment while that person is active; otherwise it falls back
   to the load owner, then roles (founder).
3. **Permissions** (founder): `work.load_owner` (owner, admin, manager, dispatcher) sets or clears a load's owner;
   `work.assign` (owner, admin, manager) assigns, reassigns or unassigns others; `work.claim` (every office role) claims
   an item nobody active holds and that the caller can act on now, or gives back their own. Assignment never grants a
   permission: an assignee must have a role that can resolve the item, and every action is still checked against
   their own role. A person who can't see an item (for example billing items without `billing.read`) can't assign
   or claim it.
4. **Safety.** Only active members of the same organization (checked by the API and by a database trigger).
   Inactive people are skipped when showing responsibility (`namedPersonInactive`). Commands are idempotent, check an
   expected version (0 when nothing was recorded yet), and lock the load, so concurrent changes queue up. Every
   version is kept (`load_owner_event`, `work_assignment_event`), nothing is deleted, and each change is audited
   (`work.load_owner_changed`, `work.assignment_changed`).
5. **Views** on the list: mine, team (my roles can resolve it), unassigned (roles only), waiting (someone else).

## Not yet

Due dates and escalation reminders (founder: after carrier testing); a sole-manager release exception for holds;
names in the list (the screen reads names from the membership list).
