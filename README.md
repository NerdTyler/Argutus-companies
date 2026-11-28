# ArgutusCompanies

A Bukkit/Paper plugin that adds player-run **companies** to the Argutus Gaming
Minecraft servers — a business layer that runs parallel to ArgutusFactions.
A player can belong to a faction *and* a company at the same time: factions
are politics, companies are business.

## What it does

- **Found a company** and become its CEO; appoint a **board**, hire
  **employees**, run a company treasury (Vault), and pay **payday wages**.
- **Claim land** with per-chunk upkeep; designate an **HQ**. Companies can
  hold land *inside* faction territory with the faction's permission
  (**tenancy** — revocation means eviction with a grace period).
- **Board pushout:** the board can vote the CEO out and install a successor.
- **Industry identity** tied to ArgutusCore jobs, with a crew bonus for
  members working together, company storage, protected claims, death cover,
  and company tiers.
- **Contracts board:** factions and players post escrowed jobs; companies
  bid, deliver, and get paid.
- **Government climate:** each ArgutusFactions government type holds
  different power over companies in its borders — Fascist charters and
  nationalization at cheap state contract rates, Monarchy monopolies,
  Junta requisitions, Republic due-process rights, Collective
  collectivization votes, Oligarchy near-zero state power, Anarchist none.
- **Conflict suite:** corporate espionage (intel, treasury siphon, moles),
  employee **strikes**, and **debt takeovers** (buy a broke rival's debt,
  seize its HQ).
- **All management is GUI-driven** (`/company` inventory menus); commands
  remain available for console/admin. Theater events (foundings, pushouts,
  strikes, takeovers) post to the community chat through the MC Bridge.

The full design is in [SPEC.md](SPEC.md).

## Builds

- `plugin-vanilla-build/` — Paper 26.3 (JDK 25)
- `plugin-hybrid-1.21.1/` — MC 1.21.1 / Youer (JDK 21)

Version 1.0.0 is live on both Argutus servers (deployed 2026-11-27).
Version 1.1.0 adds **Banking & loans** (SPEC §18): chartered banking
companies, transfer-only loans with a grace/penalty/default ladder,
deposits with a 0.40 reserve and a bank-run freeze, the faith ×
government usury matrix, sovereign loans with the waivable capital
floor, Director borrowing gates, NPC banks and citizen microloans —
GUI + text parity throughout. 1.1.0 is built and staged, not deployed.
Dependencies: Vault (+ an economy provider), ArgutusFactions,
ArgutusCore, BlueMap (HQ markers).
