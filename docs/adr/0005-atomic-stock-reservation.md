# 0005. Stock reservation with a conditional UPDATE

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

The product service reserved stock as read-modify-write: load the product, check the quantity, save the new value.
Two concurrent orders could both read the same quantity and both succeed, so more items were sold than were in stock.
An order reserves several products at once, and either all of them must be reserved or none.

## Decision

- The check and the decrement are one statement:
  `UPDATE product SET quantity = quantity - :q WHERE id = :id AND quantity >= :q`.
  The row lock makes concurrent updates wait, and the condition is re-checked on the latest version of the row.
  Zero updated rows means "not enough stock" (409) or "no such product" (404).
- All items of an order are reserved in one transaction; one missing item rolls back the whole reservation.
- Items are processed in the order of product id, so two orders with the same products lock the rows in the same
  order and cannot deadlock.

## Alternatives

- **Optimistic locking (`@Version`):** correct, but under contention most attempts fail and need a retry loop.
- **`SELECT ... FOR UPDATE` and then update:** two round trips per item and the same result.
- **Serializable isolation:** the database detects conflicts, but the application still needs retries.
- **Redis counters:** fast, but the stock would leave the transaction with the rest of the product data.

## Consequences

- No overselling: `StockReservationIT` runs 50 concurrent buyers for 10 items and gets exactly 10 reservations.
  Without the id ordering the test of crossed orders fails with Postgres `deadlock detected`.
- The stock check in the order service before the reservation is only a hint; the reservation is the real check.
