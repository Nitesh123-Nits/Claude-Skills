# How the domains differ

All of these are "orders and payments with a database". The difference is **what must never go wrong, and how long you have to put it right**. That decides the consistency model, the locks and the architecture.

## At a glance

| | Must never happen | Consistency where it counts | Contended resource | Time scale | Usual repair |
|---|---|---|---|---|---|
| **Banking** | Money created, lost or edited | Strict, in one transaction | Account balance | Business day, value date | Reversing journal |
| **Financial apps** | Units given without payment, or payment without units | Strict inside, reconciled with providers | Order state shared with a provider | NAV cut-off, T+n settlement | Refund or re-allotment after reconciliation |
| **E-commerce** | Selling what is not there, or charging without an order | Strict for stock and payment, eventual for the rest | Stock of a popular item | Minutes to days | Cancel, refund, substitute |
| **Delivery** | A parcel nobody is responsible for | Strict for custody and assignment, latest wins for location | Courier and vehicle capacity | Hours to days | Reattempt, return to origin, claim |
| **Food delivery** | A paid order nobody cooks or collects | Strict for assignment and payment, best effort for live position | Rider and kitchen at peak | Minutes: food gets cold | Reassign, refund, credit |
| **General apps** | Data shown to the wrong person, or lost updates | As the feature needs | Usually none | Varies | Edit or restore |

## The same question, different answers

**"The payment call timed out."**
Banking keeps the hold and enquires, however long that takes. A financial app must also ask whether the investment cut-off passed, because the price changes. A shop can hold the stock for a few minutes, then release it and refund later if the money did arrive. A food order cannot wait: tell the customer within seconds, and do not start cooking on an unknown.

**"Two users want the same thing at once."**
In banking the row lock is short, and the second one sees the new balance. In a flash sale thousands want the same row, so reserve stock with a conditional decrement or split it into buckets. In dispatch the thing is a rider: offer, wait for acceptance, time out, offer to the next.

**"Something booked was wrong."**
A bank reverses and rebooks. A shop issues a credit note. A courier adds a tracking event. A general app may simply update the row, and forcing an append-only ledger on it would be overengineering.

**"What can be stale?"**
Never the balance used to approve a debit. A product page can be seconds old if checkout checks again. A rider's position is stale by nature, so show its age.

## Why not one skill?

Rules that are essential in one domain are harmful in another. Maker-checker would ruin a food order, and "cancel and refund" is not something a bank may do to a booked transfer. A single skill would have to hedge each sentence. Separate ones can be direct, and you install only what your project is.

What they share (idempotency, outbox, authorisation, testing on a real database) is repeated briefly in each skill, in that domain's terms, so that every folder works on its own.

## Choosing

- You **keep** customer balances: `banking`
- You **arrange** investments or insurance and others hold the assets: `finance`
- You sell goods from stock: `ecommerce`, and `delivery` as well if you run your own fleet
- Restaurants, riders and live orders: `food-delivery`
- Anything else: `foundations`

`banking`, `finance`, `ecommerce` and `delivery` are available so far. The others are planned, and this page is their starting brief.
