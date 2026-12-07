# 0004. Synchronous calls with Resilience4j, no fallbacks, no retry of reservations

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

Checkout in the order service calls the cart service and the product service over HTTP. The original code had
Resilience4j annotations on private methods (Spring AOP ignored them), a retry around the whole checkout (a retry
after a successful reservation reserved the stock twice) and a fallback that returned an empty order, which was
then saved and returned with 200.

## Decision

- Inter-service calls are Spring HTTP Service Clients (`@HttpExchange` interfaces), resolved through Eureka by
  Spring Cloud LoadBalancer. OpenFeign is not used.
- Resilience4j annotations sit on public methods of separate `*Gateway` beans, so the proxy applies them:
  `@Retry` outside `@CircuitBreaker`.
- Retry: 3 attempts with exponential backoff, only on 5xx and network errors, and only for idempotent calls
  (read the cart, read availability, clear the cart). The reservation is **not** retried.
- The circuit breaker does not count 4xx as failures: "not found" or "conflict" is a valid answer of a healthy service.
- No fallbacks. A failed call becomes a `ProblemDetail` error: 502 when the neighbour failed, 503 while the circuit
  is open or no instance is registered. Nothing is saved.
- Every client has connect and read timeouts. The HTTP client is the JDK one: Apache HttpClient 5, picked by
  default because eureka-client brings it, silently repeated a GET answered with 503, which doubled the retries.

## Alternatives

- **Fallbacks with default values:** for checkout any default is a wrong order.
- **Retry the reservation with an idempotency key:** needs a reservation table in the product service; the saga in
  Stage 2 solves the same problem properly.
- **Asynchronous checkout over Kafka now:** that is Stage 2; first the synchronous flow is made correct and covered
  by tests.

## Consequences

- The client sees honest errors and never gets an empty order.
- A failure after the reservation (clearing the cart, saving the order) leaves the stock reserved without an order.
  This gap is accepted until the saga with compensations (Stage 2) and the outbox (Stage 3).
- `CheckoutIT` checks the number of attempts with WireMock, so a hidden extra retry layer fails the build.
