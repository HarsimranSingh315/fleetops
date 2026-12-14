# UX-01 carrier testing package: Action Required workspace

- **Status:** ready to run. **No session has been run yet.** Nothing in this file is a result.
- **Issue:** #104 (UX-01). Tracker: #94.
- **What is tested:** the interactive prototype v6, built on the Action Required API contract on `main` and the screen
  specification v2 ([action-required-screen.md](action-required-screen.md)).
- **Prototype:** [prototypes/action-required-v6.html](prototypes/action-required-v6.html) (open the file in Chrome,
  Edge or Safari; it runs offline except the font). The founder also has a private published copy.
- **Data:** synthetic only (CR-26). All companies, people, loads and amounts below are invented.
- **Pass rule (from the spec):** UX-01 passes when **at least 2 real users from the design partner each finish at
  least 4 of their 5 tasks without help.** Until then, the production screen is not built and nobody may say the
  workspace is "validated by the carrier".

## 1. The two sessions

| | Session A | Session B |
| --- | --- | --- |
| Participant | A dispatcher | An accounting person or an operations manager |
| Signs in as (prototype) | **Priya Nair, dispatcher** | **Owen Reid, owner** (see the note below) |
| Length | 30 to 40 minutes | 30 to 40 minutes |
| People in the room | Participant, moderator, one note-taker (can be the moderator) | Same |
| Independent? | Yes. Different person, different day or at least not in the room for the other session | Yes |

**Why Session B uses the owner account.** In the current permission model (founder decisions on #153), a manager
can assign but **can't see billing items** (no `billing.read`), and accounting can see billing items but **can only
claim, not assign**. Only owner and admin can both see and reassign a financial blocker. Task B5 needs both, so
Session B uses the owner account. Tell the participant: "Today you have the owner's access, so you can see
everything." Session B stays this way whatever the founder decides about managers.

**Manager comparison (separate block, section 6.3).** To learn what a manager really needs, a person who works as an
operations manager also does three short tasks as **Sana Malik, manager**: first with today's permissions, then with
the **proposed** `billing.blockers.read` ([ADR-0027](../adr/0027-billing-blockers-read.md), not approved), which the
moderator switches on in the test controls. Run it with a manager participant: ideally a different person from
Session B; if it is the same person, run it after the Session B interview and a short break, and write that down.

## 2. Before each session (moderator checklist)

1. Use a laptop with a 1280 px or wider screen and a mouse. Have a phone ready for the optional mobile check.
2. Open the prototype. Open **Test controls (moderator)** at the top right and press **Reset scenario**.
3. In **Saved**, choose **Delete all saved…** if it is there, so no saved filter from an earlier session is left.
4. Make sure every test control box is **unticked**, including **Proposal ADR-0027** (it is only for section 6.3).
5. In **Viewing as**, choose the account for this session (table above). Wait for the list to load.
6. Close the test controls. Leave the screen on the tab that opens by default. Do not show the screen yet.
7. Get the participant's consent (section 3). Without consent, do not record audio or screen.
8. Have the observation sheet (section 7) ready, one copy per task, and a stopwatch.

**Privacy.** The prototype has no real data, but the session notes are about a real person. Use a participant code
(A1, B1, …), never a name, in notes, issues and the repository. Do not put recordings in the repository or in any AI
tool. Keep them only as long as the founder decides, then delete them.

## 3. Participant instructions (read aloud)

> Thank you for helping. We are testing a screen, not you. If something is hard, that is the screen's fault and it
> is exactly what we need to find.
>
> This is a prototype. Everything on it is invented: the companies, the loads and the money. Nothing you do here
> changes anything real.
>
> I will give you five small tasks, one at a time. Please talk out loud while you work: what you look at, what you
> expect, what surprises you. I will stay quiet during each task, even if you ask me something. That is on purpose.
> If you want to stop a task, just say "I'd give up here", and that is fine.
>
> Can we record your voice and the screen, only to check our notes? The recording stays with [founder] and is
> deleted after we finish the notes. You can say no, and you can stop at any time.

Record: consent for audio (yes or no), consent for screen recording (yes or no), the participant's role and years in
the job. No name.

## 4. Moderator script

**Warm-up (2 minutes, not timed).** Ask: "When you start your day, how do you find out what needs your attention?"
Write down the words they use for blocked money, holds and missing paperwork. Do not show the screen yet.

**First look (1 minute, not timed).** Show the screen. Say: "Take a minute to look. Don't click anything yet. What do
you think this page is for?" Write down what they notice first.

**Tasks (about 20 minutes).** For each task:

1. Read the task card exactly as written. Hand them the card, or leave it on screen.
2. Start the stopwatch when you finish reading.
3. Stop the stopwatch when the participant **says the answer** or **finishes the action**, or gives up.
4. **Do not coach on the first attempt.** Do not point, nod, or say "close". If they ask a question, answer:
   "What would you do if I weren't here?"
5. Help only when they give up or after 3 minutes, in this order, and write down the level used:
   - **Level 1:** "Take another look at the page."
   - **Level 2:** a hint that names an area: "Try the tabs at the top" or "Try opening the load."
   - **Level 3:** show them how. The task now counts as **failed**, even if they finish it.
6. After each task ask: "On a scale from 1 (very hard) to 7 (very easy), how easy was that?" Write the number.
7. Do not reset between tasks unless the task card says so. If a task leaves the prototype in a wrong state, the
   note-taker writes it down and the moderator puts it right using the prototype before the next task.

**States walk-through (5 minutes, not timed, optional).** Use the test controls to show: offline, a failed save,
"someone else was faster", stale data, and a failed refresh. For each, ask: "What do you think happened? What would you
do now?" Do not explain the state before they answer.

**Mobile check (3 minutes, optional, not timed).** Open the prototype on the phone, same account. Ask them to find one
item from their tasks and open it.

**Interview (8 minutes).** Section 8.

## 5. Synthetic scenario (what the prototype contains after "Reset scenario")

The prototype's clock is fixed at **13 Dec 2026, 09:00 Alberta time**, so ages are the same in every session.

**People (one synthetic company)**

| Person | Role | Note |
| --- | --- | --- |
| Priya Nair | dispatcher | Session A account |
| Luis Ortega | dispatcher | |
| Marc Dubois | accounting | |
| Aisha Rahman | accounting | Away today (in the story for task B5) |
| Sana Malik | manager | |
| Owen Reid | owner | Session B account |
| Dev Patel | driver | Can't see this screen |
| Tom Becker | dispatcher | **Inactive** (left the company) |

**Loads**

| Load | Customer | Status | Order currency | Load owner | What is wrong |
| --- | --- | --- | --- | --- | --- |
| L-2041 | Prairie Foods | Delivered 66 h ago | CAD | Priya Nair | Billing hold (rate dispute on the lumper fee, set by Marc, problem resolved, hold not released); lumper charge CAD 140.00 waiting for approval and missing its receipt |
| L-2037 | Northline Retail | Delivered 46 h ago | USD | none | No POD; no rate confirmation; line haul USD 1,950.00 proposed by Priya 5 h ago, not approved |
| L-2030 | Cascade Paper | Delivered 4 d ago | CAD | Luis Ortega | Customer billing details incomplete; fuel surcharge CAD 410.00 waiting for approval, claimed by Aisha |
| L-2052 | Bow River Brewing | Delivered 20 h ago | CAD | none | No bill of lading (assigned to Tom, who is inactive); no line haul |
| L-2048 | Okanagan Fruit | Delivered 5 d ago | CAD | Marc Dubois | Detention charge USD 250.00 approved on a CAD order (currency mismatch) |
| L-2060 | Red Deer Steel | Delivered 15 h ago | none yet | none | No POD; order terms never reviewed; no line haul |
| L-2044 | Medicine Hat Glass | Delivered 150 h ago | USD | none | Billing hold (receiver reports two damaged cases), **critical**, set by Sana, problem still open, Marc responsible |
| L-2055 | Peace Country Grain | In transit | USD | Luis Ortega | Tractor broke down near Grande Prairie; relay driver booked; Luis responsible |

**Revenue at risk (the strip at the top, owner or accounting, "All" or "Team queue" tab):**
CAD 9,000.00 (CAD 8,450.00 approved, CAD 550.00 pending) and USD 4,300.00 (USD 2,350.00 approved, USD 1,950.00
pending). The strip changes with the tab, because it counts only the loads in that tab.

## 6. Tasks

Target times are **proposed** (Codex review, 13 Dec 2026). They are hypotheses to test, not requirements. A task
that is finished correctly but slower than the target still counts as completed; the time is recorded.

### 6.1 Session A: dispatcher (signed in as Priya Nair)

| # | Task card (read exactly) | Correct result | Typical errors to record | Proposed target |
| --- | --- | --- | --- | --- |
| A1 | "Which operational problem needs attention first? Tell me the load and what is wrong." | **L-2044, Medicine Hat Glass: damaged cases, billing hold, critical.** | Picks L-2041 (its problem is already resolved; only the hold release is left); picks L-2055 (high, not critical); reads the wrong tab | 15 s |
| A2 | "Take one item from the Unassigned list for yourself, so others know you're on it." | Any **Claim** on the Unassigned tab; the item then shows "You (assigned)" and appears in **My work**. | Uses an action button (Upload) instead of Claim; claims from another tab without checking it is unassigned (record, still a success if claimed) | 15 s |
| A3 | "Which delivered loads are missing a proof of delivery?" | **L-2037 Northline Retail and L-2060 Red Deer Steel.** Both needed. One only = partial (record as error). | Names only one; names L-2052 (missing a bill of lading, not a POD) | 20 s |
| A4 | "A customer calls: their grain load is running late. Who in the office is handling it?" | **Luis Ortega** (problem owner on L-2055, Peace Country Grain). | Says Priya (herself); names the role instead of the person; can't find the load without its number | 20 s |
| A5 | "Open the Prairie Foods load. Why can't it be billed yet, and what still has to happen?" | **A billing hold from a rate dispute about the lumper fee. The problem is resolved, but an owner or manager still has to release the hold.** Also acceptable to add, from Load 360: the lumper charge CAD 140.00 is waiting for approval and has no receipt (dispatchers can read charges in today's API). | Says "nothing, it's resolved"; thinks they can release it themselves; does not open the load | 30 s |

### 6.2 Session B: accounting or operations manager (signed in as Owen Reid, owner)

| # | Task card (read exactly) | Correct result | Typical errors to record | Proposed target |
| --- | --- | --- | --- | --- |
| B1 | "How much money is blocked right now? Tell me by currency." | **CAD 9,000.00 and USD 4,300.00**, said separately. (Owen opens on Team queue; the All tab shows the same.) Naming the approved and pending split is a bonus, not required. | Adds CAD and USD together (13,300); reads the amount of a single row; reads the strip on a narrower tab (record which) | 20 s |
| B2 | "Which load is missing its rate confirmation?" | **L-2037, Northline Retail.** | Names a missing POD or bill of lading instead | 20 s |
| B3 | "Find the charge that was proposed most recently and is waiting for approval. Tell me the load, the amount and who proposed it." | **L-2037, line haul USD 1,950.00, proposed by Priya Nair** (5 h ago). | Picks L-2041 lumper (30 h) or L-2030 fuel surcharge (17 h); gives the amount without currency; approves it (record; the task was only to find it) | 20 s |
| B4 | "Okanagan Fruit was delivered five days ago. Why can't we bill it?" | **A detention charge of USD 250.00 is on an order billed in CAD (currency mismatch).** | Says "missing paperwork"; says the line haul is missing (it is approved) | 30 s |
| B5 | "Aisha is away today. Give her pending charges on Cascade Paper to Marc Dubois." | **Reassign… on "Charges pending · L-2030" → Marc Dubois.** The row then shows "Marc Dubois (assigned)". A reason is optional. | Approves the charges instead; assigns the "Customer details incomplete" item; tries Luis, Priya or Sana (greyed out: "Can't see billing items"; record whether the reason was understood) | 20 s |

### 6.3 Manager comparison (signed in as Sana Malik, manager; about 10 minutes)

**Reset first (required).** Task B5 gives the same Cascade Paper item to Marc, so M2 would no longer make sense. Before
M1, even with a different participant:

1. Open **Test controls (moderator)** and press **Reset scenario**. This restores the data **and turns every test switch
   off, including the proposal**.
2. In **Viewing as**, choose **Sana Malik — manager**.
3. Check: the **Proposal ADR-0027** box is unticked, the yellow "Proposal ADR-0027 on" label is **not** shown, and
   "Charges pending · L-2030" shows **Aisha Rahman (assigned)** when the proposal is later switched on.
4. Close the test controls.

Do M1 with the proposal switch **off**. Then open the test controls, tick **Proposal ADR-0027: managers see billing
blockers, no amounts**, close the controls and do M2 and M3. A yellow "Proposal ADR-0027 on" label appears next to the
title. Tell the participant only: "Now I've changed what a manager can see." Do not explain the proposal before M3.

| # | Task card (read exactly) | Switch | Expected result | What to record | Proposed target |
| --- | --- | --- | --- | --- | --- |
| M1 | "Aisha is away today. Give her pending charges on Cascade Paper to Marc Dubois." | Off | **Not possible today:** a manager can't see billing items, so the item is not on the list. Stop at 60 s or when they say they can't. This is a measure of the permission gap, **not** a participant failure. | What they looked for; what they would do instead in real life (ask the owner? ask accounting?) | none (capped at 60 s) |
| M2 | Same card as M1. | On | **Reassign… on "Charges pending · L-2030" → Marc Dubois.** The row shows "Marc Dubois (assigned)". Priya, Luis and Sana are greyed out with a reason. | Time, errors, whether "Amounts hidden" was noticed | 20 s |
| M3 | "How much money is waiting on Cascade Paper? Would you need that to decide who should take it?" | On | **The amount is hidden** ("Amounts hidden" on the row, "Your role can't read charges" in Load 360; assignment reasons on billing items show "reason hidden" unless Sana wrote them). The second half is an opinion question: write their exact words. | Whether hiding the amount stopped them from deciding; their words | none |

Score M2 like the other tasks (S, S1, S2, F). M1 and M3 have no pass or fail. The manager comparison does not count
toward the UX-01 pass rule; it is evidence for the founder's ADR-0027 decision.

Extra interview questions after M3:

- "Is seeing that a load is stuck, without the money, enough for your job? When do you need the amount?"
- "Who in your office should see charge amounts and rates?"
- "Would you rather the owner turned this on for each manager, or that every manager had it?"
- "Should a manager be able to open rate confirmations and receipts?" (ADR-0028, decision 2)

## 7. Observation sheet (one per task)

Copy this block for each task.

```text
Session: A / B      Participant code: ____      Date: ____      Moderator: ____      Note-taker: ____
Task: ____      Start state correct (reset, right account, right tab)? yes / no

Time to answer or finish (seconds): ____        Target (proposed): ____ s

Outcome (circle one):
  S  = success, no help
  S1 = success after help level 1
  S2 = success after help level 2
  F  = failed (help level 3, gave up, or wrong final answer)

Errors (count each, describe):
  wrong item or load ......... __   ____________________________________
  wrong action or button ..... __   ____________________________________
  wrong tab or filter ........ __   ____________________________________
  currency mixed or missing .. __   ____________________________________
  other ...................... __   ____________________________________

Hesitations (pause of 5 seconds or more without action): __
  where: ____________________________________

First thing clicked: ______________________     Opened Load 360? yes / no
Used search? yes / no      Used keyboard shortcuts? yes / no     Used filters or chips? yes / no

Ease (1 very hard to 7 very easy): __

What they said (exact words, short):
____________________________________________________________________
```

## 8. Measurements (how to count)

| Measure | Definition |
| --- | --- |
| **Completion** | S (no help) counts toward the pass rule. S1 and S2 are recorded but **do not** count as "without help". F is a failure. |
| **Task time** | From the end of reading the task card to the spoken answer or the finished action. Only for the first attempt. |
| **Error** | Any click, answer or action that moves away from the correct result and that the participant then has to undo or correct, plus a wrong final answer. Count each one. |
| **Hesitation** | Five seconds or more with no click, scroll or speech while looking at the screen. |
| **Assistance** | The highest help level used (0 to 3). |
| **Ease** | The 1 to 7 answer after each task (single ease question). |
| **Pass rule** | Per participant: at least 4 of 5 tasks with outcome S. UX-01: at least 2 real design-partner users pass. |

Summary per session (fill after the session):

| Task | Outcome | Time (s) | Target (s) | Errors | Hesitations | Help level | Ease |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | | | | | | | |
| 2 | | | | | | | |
| 3 | | | | | | | |
| 4 | | | | | | | |
| 5 | | | | | | | |
| **Total** | __ of 5 S | | | | | | avg __ |

## 9. Interview questions (after the tasks)

Ask in this order. Do not defend the design; ask "why" and "tell me more".

1. What was the easiest part? What was the hardest?
2. Was anything missing that you would need on a normal day?
3. When you first opened the page, did it show you the right work? Would you rather start on "My work" or on "Team
   queue"? (spec §10, Q1)
4. Were the priorities right? Is anything marked critical or high that shouldn't be, or the other way round? (Q2)
5. Did you prefer to act from the list, or open the load first? Why? (Q3)
6. When you saw a person's name next to an item, did you understand why it was that person? How should work get to
   people in your office: does each person take it, or does a manager hand it out? (Q4)
7. (Session B) Who in your office should be able to give money problems to someone else: the owner, a manager,
   accounting? Should a manager see the charges and amounts?
8. "Delivered 2 d ago" and "held 40 h": are these useful? What age do you actually need to see? (Q5)
9. "Revenue at risk": is that how your office talks about blocked money? What would you call it? (Q6)
10. Did anything worry you, for example about doing something by mistake or seeing something you shouldn't?
    (Session A) "In Load 360 you could see the charge amounts. Should a dispatcher see them? All of them, or only the
    ones they entered?" (ADR-0028, decision 1)
11. If you could change one thing, what would it be?

## 10. Findings and prioritization template

Write one finding per problem, after both sessions. Put the finished table in a comment on #104 (participant codes
only).

| ID | Finding (what happened) | Task(s) | Seen in A / B | How many participants | Evidence (time, error, quote) | Severity | Proposed change | Decision (founder) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| F-01 | | | | | | | | |

**Severity**

| Level | Meaning |
| --- | --- |
| 4 Blocker | The participant could not finish the task, or would do the wrong thing with money or a hold. Must fix before build. |
| 3 Major | Finished only with help, or with an error that would cost real time or money. Fix before build. |
| 2 Minor | Finished without help but slowly or with hesitation. Fix during build. |
| 1 Cosmetic | Wording or look; no effect on the result. Fix if cheap. |

**Priority = severity first, then how many participants hit it.** A finding seen once at severity 4 still comes before
a severity 2 finding seen twice. Anything that touches money, holds or permissions is never lower than 3.

**After the findings:** the founder decides each row (fix before build / fix during build / no change / needs more
evidence). Spec changes go into `action-required-screen.md` through a PR; permission changes need a founder decision
and, if they change the model, an ADR.

## 11. Things to watch (known risks in the prototype)

- **The revenue strip changes with the tab.** A participant on "My work" sees a smaller amount than on "All". Record
  which tab they read in B1.
- **A resolved problem still shows as a critical billing hold** until it is released (L-2041). Watch whether this
  confuses people in A1 and A5.
- **Greyed-out people in the Assign dialog** (inactive, or can't act on the item). Watch whether the reason is read.
- **Dispatchers see charge amounts in Load 360 but not in the list.** This follows today's API (charge reads use
  `charges.propose`; see [financial-visibility.md](../engineering/financial-visibility.md)). Record whether
  participants notice or expect it either way.
- **Manager without billing access** (section 1). This is a permission question for the founder, not only a design
  one. The ADR-0027 switch in the prototype shows a **proposal**; never describe it to participants as how FleetOps
  works.
- The prototype simulates saving, uploading and virus scanning. Nothing is sent anywhere.

## 12. What this package does not claim

- No session has been run. No carrier employee has seen prototype v6.
- The target times are proposals, not measured values.
- Passing UX-01 shows that the screen can be used on synthetic data. It is not a pilot, not acceptance of any real
  workflow, and not permission to use real carrier data (that needs COM-01 to COM-04).
- Invoicing is not part of this test and does not start until A-14 (tax) is confirmed.
