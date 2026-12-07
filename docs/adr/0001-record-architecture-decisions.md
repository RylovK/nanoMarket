# 0001. Record architecture decisions

- **Status:** Accepted
- **Date:** 2026-12-07

## Context

The project changes stage by stage (see `plan/ROADMAP.md`), and many choices are not obvious from the code:
why a library was not used, why a call is not retried. The roadmap is a plan, it is rewritten as the work goes
on, and the reasons get lost.

## Decision

Significant decisions are recorded as Architecture Decision Records in `docs/adr`, in the format of
Michael Nygard: context, decision, alternatives, consequences. One file per decision, numbered, never edited
after acceptance; a changed decision gets a new ADR that supersedes the old one.

A decision is significant if it is hard to reverse or affects several services: storage, communication style,
consistency, build and deployment, testing strategy.

## Consequences

- The pull request that implements a decision also adds its ADR.
- The ADRs 0002–0007 record the decisions of Stage 0 after the fact.
