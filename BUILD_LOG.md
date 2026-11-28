# BUILD_LOG — ArgutusCompanies

## Phase 10 — Banking & loans (SPEC §18), 2026-11-27

Version **1.1.0** (vanilla) / **1.1.0-hybrid1** (hybrid), built + tested +
staged ONLY — not deployed (coordinator deploys later).

### Built, per §18 subsection
- **§18.1 Bank:** `banking` added as a company industry; lending gated on
  HQ-territory faction charter (existing §7 charter store; Anarchist /
  wilderness need none), `banking.min-capital` equity test, NPC and player
  banks under identical law.
- **§18.2 Money:** zero faucets — origination/servicing/interest are
  transfers; origination fee (1%) drawn from the borrower and paid to no
  one (burned); late penalties split half lender / half burned. R9: no
  concentration lever anywhere.
- **§18.3 Loans:** Loan ledger record (creditor/borrower/party types,
  principal, per-day rate, term, collateral, purpose); total locked at
  signing `principal × (1 + rate × days)`, equal daily installments, no
  compounding; apply → approve/counter/decline → borrower confirms the
  priced terms → fee burns → principal transfers; personal/company caps;
  pro-rata prepayment (interest only on days elapsed); loan sales at any
  price with terms unchanged and borrower notified.
- **§18.4 Collateral:** CLAIM / ITEM (vault record) / EQUITY / REVENUE
  pledges recorded at signing; contract escrow never touchable; NO
  self-help — execution requires a Justice court order recorded via
  `bank admin courtorder`. **R11:** a defaulted equity pledge + court
  order lets the creditor install the CEO (`bank execute`, GUI parity).
- **§18.5 Servicing:** 04:00 America/Detroit daily cycle, ordered after
  upkeep + payday (wages first — a loan never starves a payroll);
  shortfalls enter the ladder automatically with notices.
- **§18.6 Ladder:** grace 3d → penalty 7d (penalty rate clamped to the
  usury cap) → DEFAULT: Justice case filed (ledger flag + event),
  collateral execution filed, DEFAULT credit entry, §8 debt state set
  for company borrowers (one shared state), debt tradable via sellloan.
  No imprisonment for debt. **R10:** garnishment floor 0.10 enforced in
  `BankMath.garnishmentShare` (harsher lawful, softer raised); Republic
  carve-out zeroes ONLY garnishment (`banking.republic-forbids-garnishment`
  + republic government); DEFAULT record + server-wide lockout bind
  Republics. Garnishment draws at payday after the wage lands.
- **§18.7 Deposits:** deposit accounts as bank LIABILITIES (told to the
  depositor in GUI + text); reserve fraction 0.40 enforced for lending;
  deposit interest paid from bank treasury at the cycle; withdrawals on
  demand; shortfall → liquidity FREEZE (public `bank_freeze` bridge
  event), queue in request order paid pro-rata per cycle, lending halted,
  thaw event when the queue clears. **R8:** no server insurance; opt-in
  chartering-faction guarantee (`bank guarantee`, charter-bound).
- **§18.8 Sovereigns:** FACTION borrowers serviced from the faction
  treasury; capital/HQ claim unpledgeable by default; **R12** waiver act
  recorded on the credit record + Annals-style event, per-loan, buys the
  configured rate discount; default posts a Crown legitimacy LEDGER
  event + grievance flag (no score touched), credit lockout mirrors the
  bond-default rule via the shared ledger.
- **§18.9 Directors:** overspend definition, bridge-loan test and
  VICEROY debt-ceiling test in `BankMath`; ceilings stored per faction
  (`bank admin ceiling`), checked on faction origination; NPC-faction
  borrowing itself belongs to the NPCs plugin — this build enforces the
  gates at the Companies signing desk.
- **§18.10 Usury:** `FaithHook` (config override → reflective
  ArgutusFaith probe → PERMITTED); `BankMath.effectiveRateCap` reads
  Faith FIRST (FORBIDDEN = rate 0, lending still legal), then government
  cap (Republic statutory config, Collective hardest, Oligarchy /
  Anarchist uncapped, Theocracy faith-governed); signed loans never
  repriced retroactively.
- **§18.11 NPC banks:** companies flagged `bank.npc` run the LEND step
  at the cycle (collateralized + clean record + within caps + lendable,
  else silent decline); citizen microloans (cap = a week's wages design
  default 150), citizen defaults below `banking.citizen.justice-floor`
  take a credit entry only, never a Justice case; player banks may
  switch microloans off (GUI + command).
- **§18.12 Interface:** GUI Bank page (vault, application queue with
  priced terms + confirm screens, loan book, deposit ledger, credit
  lookup) and Borrower page (my loans, cure/prepay with confirms, apply
  wizard bank→amount/term/rate/collateral/borrower, deposit/withdraw,
  my credit record) in the `/company` hub; full text parity under
  `/company bank …` with tab completion (banks, loan ids, application
  ids); console/RCON admin: audit, freeze/thaw, courtorder, execute,
  foundingloan, setnpc, ceiling, forcestate, service.
- **§18.13 Config:** the whole `banking:` block added to config.yml with
  the design defaults verbatim, plus matrix/garnishment maps and two
  flagged unruled defaults (`capital-waiver-rate-discount: 0.25`,
  `citizen.justice-floor: 500` — §18 gives the mechanic, no number).
- **§18.14 Ledger:** `banking.yml` is the single debt store;
  `outstandingDebtOf` = active principal remaining + penalties + §8
  arrears; **R13** founding loans at the token 0.0005/day, 60d,
  unsecured, creditor = chartering faction (`bank admin foundingloan`);
  credit record permanent, readable by banks/borrower, lockout derived
  from open DEFAULT entries.

### Tests
JUnit, house style. Hybrid: **38 run, 0 failures** (18 new BankMathTest +
Industries banking assertions). Vanilla: **38 run, 0 failures**.

### Known scope notes (flagged, never silent)
- Justice and Crown have no plugin API in this tree: case filings,
  court orders and legitimacy events are ledger state + structured log
  events (`COMPANY_EVENT|…`, `CROWN_EVENT|…`) for the bridge/Justice
  layer to consume, exactly like the existing theater pattern.
- ITEM collateral is a recorded vault pledge (description + loan link),
  not a physical chest transfer; CLAIM/EQUITY/REVENUE execute in code.
- REVENUE pledges are serviced inside the installment draw (the cycle
  draws the full installment from the faction treasury first).
- Deposit accounts are personal (Vault-railed) in this build; company /
  faction depositors route through their treasuries' own panels in the
  text layer design but are not separately accounted here.
