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

## Phase 10 — Stock market (SPEC §19), 2026-11-27

Tyler's order (main chat, 2026-11-27 22:09 EST): "Add it to the
program." Companies 1.2.0 / 1.2.0-hybrid1. SPEC §19 written first
(§§19.1–19.14, house style), then built to it. Valuation-priced
shares — NOT an order book; the company is the counterparty.

### Built, per §19 subsection
- **§19.1 Pool model:** buys are primary issuance (trade value into
  the treasury, shares out of the authorized pool); sells are
  redemptions (treasury pays full value, seller receives value minus
  spread). The spread is BURNED on both sides — a sink, paid to no
  one. Issuance/redemption is value-neutral by construction.
- **§19.2 ONE registry:** `market.yml` (MarketStore) is the single
  book of ownership — free holdings per holder (PLAYER / COMPANY /
  FACTION money-rail identities), pledge escrows keyed by loan id.
  Escrowed shares are in NO ONE's free holding while escrowed.
- **§19.3 Listing:** CEO-only; founder allocation at listing; every
  live §18 EQUITY pledge on the company converts into escrowed
  registry shares at listing. Delist gate: the CEO must hold every
  non-escrow share (no squeeze-out in v1 — fork F1 in the report).
- **§19.4 Price:** recomputed ONLY at the daily close.
  marketCap = window-averaged treasury closes + §17.4 book lines
  (HQ 250 / ops claim 100 / tier 100) + max(0, avgDailyEarnings)
  × 30 − outstanding debt (§18.14 read); price = max(min-price,
  cap / outstanding). The live treasury balance never enters it.
- **§19.5 Earnings:** operatingResult(day) = treasury delta −
  noted capital flows − related-party inflows. Capital choke points
  noted: member treasury deposits/withdrawals (CompanyManager),
  loan principal both directions incl. the pro-rata principal share
  of installments and prepays (BankManager), founding loans, share
  issuance/redemption/dividend flows. Related party = shared
  controller key (registry majority, else CEO, plus ownerFaction)
  between contract poster and acceptor, checked at completion.
- **§19.6 Trades:** fixed intraday close price; per-holder daily
  cap (10% of outstanding, buys+sells together); buys bounded by
  the authorized pool, sells by treasury liquidity above the
  redemption floor (partial fills reported, never silent).
- **§19.7 Dividends:** at the close, after §18 servicing. Pool =
  payout ratio × max(0, avgDailyEarnings), clamped to treasury −
  reserve; suspended while the company is in §8 debt. Pro-rata to
  all holders; escrowed shares pay the PLEDGOR; the company's own
  self-holding is excluded; per-holder floor-to-cent split (sum
  ≤ pool, dust stays). Distributions are capital flows for the
  payer, operating income for a receiving company.
- **§19.8 Control & pledges — ONE ownership model:** board seat at
  ≥20% (claim installs a nominee through the existing board);
  control at strictly >50% held through `control-holding-days`
  closes, exercised through the §4 pushout effect + shared pushout
  cooldown (deposed CEO drops to employee). §18 EQUITY pledges on
  LISTED companies escrow real registry shares at signing; cure /
  close releases; default + court order + `bank execute` TRANSFERS
  the escrow to the creditor, then the existing R11 CEO install
  runs unchanged. Unlisted companies keep §18 percent pledges
  exactly as built. The market registry IS the §18 equity registry
  for listed companies — unified, not parallel.
- **§19.9 Machines:** NPC companies (bank NPCs automatically; any
  company via `market admin npctrader`) and faction Directors trade
  at the close, at the same published price, bounded by per-cycle
  budgets (5% / 2% of treasury), 25% stake caps, and the daily cap.
  Machines buy only at or below SETTLED value (window excluding the
  latest day) and never deal in their own shares; Directors respect
  the ceiling store (0 = does not trade) and never call control —
  the machine step has no control path at all (structural, like the
  Director NEVER list).
- **§19.10 Close order:** market dailyTick rides the 04:00 Detroit
  cycle AFTER wages/upkeep and AFTER §18 servicing: sample closes →
  dividends → reprice → machine step.
- **§19.12 Interface:** /company hub gains a Stock market button
  (member + no-company views) → listings, per-company trading page
  (buy/sell with quote + confirm, actor mode self/company/faction,
  board-seat claim, control exercise, CEO listing desk: list /
  delist / dividend policy), portfolio page. Full text parity:
  `/company market list|info|portfolio|buy|sell|listcompany|delist|
  dividend|control|boardclaim` with tab completion (subcommands,
  listed companies, actor modes); console/RCON admin:
  `market admin close|npctrader|ceiling|audit`. Controller-navigable
  (all flows are hub buttons + chat prompts, no typing-only paths).
- **§19.13 Config:** the whole `stock-market:` block added to
  config.yml — every value a DESIGN DEFAULT (the §12 `market:`
  exchange block is a different feature; no key collision).

### Tests
JUnit, house style. Vanilla: **54 run, 0 failures** (16 new
MarketMathTest). Hybrid: **54 run, 0 failures**. The new suite
includes the §19.11 attacks as simulations over the pure math:
wash-trade cycles between cooperating accounts burn exactly the
spread on every leg and can never net positive (the treasury comes
back whole, the pair does not); related-party inflows subtract
whole from the operating result (a pumped 900 measures 0) and
capital round-trips measure 0 on both days; dividend pool comes
only from measured profit, keeps the reserve, and the split
conserves the pool to the cent (sum ≤ pool, dust stays).

### Known scope notes (flagged, never silent)
- Holders in v1 are players / companies / factions — the money
  rails this plugin owns. Citizen (NPC-person) shareholding would
  need NPCs-plugin rails; deferred as fork F3, not silently dropped.
- Pledge escrow draws from ONE source (CEO's free holding first,
  then the company's self-holding), partial if short, with the §18
  percent record as backstop — fork F2.
- Deploy state at build time: jars staged hash-verified on the
  ThinkPad as `.new` files for BOTH servers; neither deployed
  (vanilla had players online; hybrid was mid-restart by another
  coordinator's deploy). Gated deploy chains land them at verified
  empty windows.

## Rulings Pass 2 — the three forks (SPEC §19.3/§19.8/§19.15), 2026-11-27

Version **1.3.0** (vanilla) / **1.3.0-hybrid1** (hybrid), built + tested +
staged ONLY — not deployed. Tyler's rulings (2026-11-27 22:40 EST):
"npcs can be investors, do all 3" — all three alternatives adopted over
the 1.2.0 builder's keep-as-built recommendations. SPEC §19 amended
first (Rulings Pass 2 header, §19.2/19.3/19.6/19.7/19.8/19.12/19.14,
new §19.15).

### Built
- **F1 — Squeeze-out delisting (§19.3):** a CEO with outside holders
  delists by force-buying ALL minority (non-escrowed) shares at the
  last close price, funded from his PERSONAL balance (never the
  treasury); if he cannot fund it, the delist fails and nothing
  moves. Full close price, no spread (forced sellers did not choose
  to trade); shares transfer to the CEO; escrows are NOT bought out
  and survive. `MarketMath.squeezeQuote` is the single quote both
  surfaces show: GUI listing-desk confirm lines + text
  `/company market delist` prints the quote and requires
  `delist confirm`. A citizen minority blocks the squeeze while the
  purse rail cannot pay them (money is never destroyed by a
  missing/refusing rail).
- **F2 — Pro-rata pledge escrow (§19.8):** equity pledges on listed
  companies now escrow shares drawn PRO-RATA across ALL free
  holders (`MarketMath.proRataDraw`, exact integer arithmetic:
  floors + largest remainders, deterministic; total equals the
  pledge amount to the share; pledge > float takes the whole float,
  §18 percent record backstops the rest). The registry records the
  per-holder source split on MarketListing (`escrowSources`,
  persisted in market.yml with legacy single-pledgor migration):
  release restores EACH holder exactly; execution transfers the
  whole pool to the creditor as before; escrowed shares' dividends
  pay their source holders pro-rata.
- **F3 — Citizen investors (§19.15):** CITIZEN holder type in the
  registry. Companies exposes the citizen API on MarketManager
  (`isListed`, `marketPrice`, `listedCompanyIds`, `citizenShares`,
  `citizenBuy`, `citizenSell`) running the SAME core trade path
  (same price/spread/caps/floor); citizen money moves only through
  the new `NpcsHook` into ArgutusNPCs' purse seam family
  (`citizenPurse` / `withdrawCitizenPurse` / `depositCitizenPurse` /
  `citizenReceivable` / `citizenName` on NpcManager). Players can
  never act for a citizen (authorization refuses structurally).
  Dividends to citizens are deposit-first: a refused dividend
  (dead/departed citizen, rail down) stays in the treasury.
  The NPCs side (ArgutusNpcs 1.3.1) holds the decision logic:
  `CitizenInvestor` daily pass + `CitizenInvestMath` + `MarketHook`,
  config under `citizen-investing:`.

### Tests
JUnit, house style. Vanilla: **63 run, 0 failures** (54 baseline +
5 new MarketMathTest + 4 new MarketListingTest). Hybrid: **63 run,
0 failures**. New coverage: pro-rata draw exactness/proportionality/
partial-over-float; escrow conservation (outstanding invariant),
release restores every holder exactly across two loans, execution
pool transfer + dividend base; squeeze quote at full price with the
CEO excluded and conservation on application; the F1 attack bound
(intraday wash volume cannot move the close price a squeeze executes
at); citizen holder keys + dividend split inclusion.

### Known scope notes (flagged, never silent)
- Citizen shares persist under the citizen's registry key after
  death/departure; estate/exit handling for shareholdings is NPCs-side
  future work (the purse waterfall covers cash only).
- Citizens never exercise board/control rights in v1 (no player may
  act for them, and the NPCs pass only buys); a citizen majority is
  shown on the info surfaces, it does not fire a takeover itself.
