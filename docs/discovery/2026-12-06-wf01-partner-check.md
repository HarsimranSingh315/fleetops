# 6 Dec 2026 — WF-01 partner check (CR-12)

Source: the founder, relaying the design partner's answer. No carrier documents or data were collected.

## What was asked

> Is entering an order, creating its load, and finding it on the dispatch board the first workflow you want to try? What one field would you need to evaluate it?

The founder asked the design partner (the carrier) about the workflow described in
[first-workflow-validation.md](first-workflow-validation.md).

## Facts (as stated by the founder)

- **They approve** order → load → board as the first workflow to try.
- **No extra field** was requested.

## Decisions

- The slice in ADR-0009 stays as it is:
  - an order reference;
  - one linked load;
  - pickup and delivery stops with a sequence and a location label.
- Founder approval of ADR-0009 and CR-29 followed on the same day.
- The local demo of WF-01 will show whether assignment (workflow 2) is the dispatcher's next bottleneck.
