# First workflow: questions for the design partner

For the founder to ask the carrier's owner and one dispatcher, before ADR-0009 is approved and before
any business schema is committed (WF-01, #81; CR-12). Claude doesn't contact anyone.

**How to record the answers:**
- Write them in this folder as `YYYY-MM-DD-wf01-validation.md`.
- Facts and quotes go separately from your interpretation.
- **Redact:** no customer or shipper names, addresses, rates, phone numbers or emails (see `README.md`).

## The workflow being proposed

A dispatcher enters a customer's freight order:
- the customer, their reference and the agreed rate with its currency;
- the equipment type;
- a pickup and a delivery, each with an appointment window.

FleetOps creates the load. The dispatcher finds it on a board that shows each load's pickup and delivery, with the times in each facility's time zone. Trucks, drivers and status changes come in the next steps.

## Questions

1. **Is this the right first step?** If FleetOps could do only one thing well in its first month, is "enter a load and see it on a board" it? If not, what is? (CR-12 also tests delivery-to-payment.)
2. **Where do new loads come from today?** Email, phone, a rate confirmation PDF, a broker portal? Who enters them, and into what?
3. **What must be known when a load is booked,** and what is often filled in later? (Rate? Appointment times? The customer's reference? Weight?)
4. **Shape of a load (A-04):** how many stops does a normal load have? How often are there several pickups or deliveries, partial loads, team drivers, or drop-and-hook? Does one customer request ever become two trucks, or two requests one truck?
5. **Times:** are appointments a window ("08:00–10:00") or one time? Do your loads cross time zones? (For example Alberta to BC, or into the US.)
6. **Units and money:** is weight in pounds or kilograms? Is a customer always billed in one currency (CAD or USD), or does it change per load?
7. **Equipment (A-05):** which trailer types do you run (dry van, reefer, flatbed, step deck, other)?
8. **Numbers:** what do you call a load today, and what number format do dispatchers say out loud on the phone?
9. **The board:** first thing in the morning, what does a dispatcher need to see, and in what order? What do they search by most?
10. **Who books:** who is allowed to create loads today (owner, dispatchers, office manager), and who only looks?

## What happens with the answers

- Answers to 3–8 and 10 settle the choices in ADR-0009 (section 6).
- A "no" or a "something else first" on question 1 goes back to the founder before any building continues.
