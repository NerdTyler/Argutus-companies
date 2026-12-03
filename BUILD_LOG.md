# BUILD_LOG — ArgutusCompanies

## Audit-fix sweep — 1.3.3, 2026-11-28

Version **1.3.3** (vanilla) / **1.3.3-hybrid1** (hybrid), built + tested +
staged ONLY — not deployed. Fixes from the 2026-11-28 codebase audit
(`~/workspace/argutus-audit-2026-11-28.md`). No locked number moved:
exchange math, contract math, squeeze/escrow math and garnishment
SHARES are byte-for-byte the 1.3.2 rules; the Republic garnishment
carve-out (`BankMath.garnishmentShare`, R10) is behaviorally identical
and covered by a dedicated regression test.

- **HIGH-8 RESOLVED (retired) — dead Jobs-counter seam removed:**
  `CoreHook`'s `resolveJobsCounter` / `counterAvailable` /
  `routeThroughCounter` probed method names matching nothing Core
  exposes, latched on first probe, and promised a fail-closed cap
  discipline that did not exist. A tree-wide grep across BOTH variants
  verified NO caller of the seam exists (the counter routing was
  removed from the sell path in 1.3.2 under the realism directive), so
  the seam and its misleading comments are deleted, with a retirement
  note in the class javadoc. Retirement chosen over repair: wiring it
  to Core's real `earnThroughDailyCounter` API would resurrect a
  routing Tyler deliberately removed, for zero callers.
- **HIGH-1 FIXED — hook cache-first disease (Companies hooks):**
  `CoreHook` skills seam, `FactionsHook` and `NpcsHook` (base seam +
  heir lookup latch) now follow the proven ArgutusNPCs 1.4.2 pattern:
  transients (target absent / not yet enabled / manager not yet built)
  are NEVER cached and retry on the next call; only genuine post-enable
  signature failures hard-cache, with a distinguishing log line.
  FactionsHook's treasury/members sub-resolvers were already
  success-only and are unchanged; FaithHook and BlueMapHook's
  API-not-ready branch were audit-cited exemplars and are unchanged.
- **LOW-6 FIXED — exchange tax slice can no longer burn:**
  `sellIndustryGoods` ignored the state-tax `treasuryDeposit` result
  after the treasury withdraw; a failed deposit destroyed the tax
  amount. The result is now checked: on failure the slice is refunded
  to the company treasury and the failure is logged. The success path
  is untouched (playerNet + stateTax == treasurySpent == grossFunded).
- **LOW-7 FIXED — garnishment stacking:** `applyGarnishment` computed
  every defaulted loan's draw from the FULL landing amount. Loans now
  draw in order from the remainder (new pure
  `BankMath.garnishmentDraws`), so the combined draw can no longer
  exceed the shares applied sequentially to what actually landed.
  Shares themselves — including the Republic carve-out zeroing — are
  computed exactly as before.
- **MED-15 RESOLVED — NOT a Companies defect (NPCs-side guard owed):**
  Companies-side completion consumes the held escrow exactly once:
  escrow is withdrawn at post and exists only as the contract record;
  `completeContract` sets COMPLETED first and is reachable only from
  state-guarded paths (`deliverContract` / `confirmContract` require
  ACCEPTED), and refunds fire only from OPEN/ACCEPTED
  (`cancelContract`, `contractTick`) — a completed contract can
  neither pay nor refund again through Companies. The residual hole is
  in ArgutusNPCs' reflective `CompaniesHook.npcCompleteDelivery`
  (NPCs tree, another lane): it sets COMPLETED and deposits a
  caller-supplied reward with NO state/acceptor check of its own, so
  its exactly-once property rests entirely on its single caller's
  accept-guard sequencing. The NPCs fix: re-read the live contract,
  require state == ACCEPTED and acceptorCompany == the paying
  company, and pay the reward read from the live record. (Also noted
  for that lane: the NPC path pays the full reward with none of
  Companies' contract tax / Junta premium / discount handling.)
- **LOW-8 MITIGATED — crash-window Vault/ledger skew:** the paths
  that moved Vault money or company-treasury ledgers without a prompt
  companies.yml save now save immediately: market `coreBuy` /
  `coreSell`, the `delistCompany` squeeze-out, and `applyGarnishment`
  (company-creditor leg). All other Vault-affecting paths were audited
  and already save promptly (interactive treasury/contract/deposit
  paths save in-method; payday/upkeep/bank-service/market-close daily
  cycles save in their tick wrappers). Residual exposure is only the
  Factions-treasury legs, whose ledger lives in ArgutusFactions' own
  store (outside this plugin's save reach).
- **MED-8 FIXED — atomic saves:** all three Companies stores
  (companies/contracts, banking, market) now write a temp file and
  atomic-rename over the live file; a crash mid-save can no longer
  corrupt the only copy.
- **LOW-13 FIXED — version alignment:** pom.xml was stale at 1.1.0
  while plugin.yml shipped 1.3.2; both files now carry 1.3.3 /
  1.3.3-hybrid1 in both variants.

## Realism-directive pass — 1.3.2, 2026-11-27

Version **1.3.2** (vanilla) / **1.3.2-hybrid1** (hybrid), built + tested +
staged ONLY — not deployed. Tyler's realism directive (2026-11-27
23:37 EST: "fix the bugs, keep it as realistic as possible")
redirects three 1.3.1 items and refines a fourth. **96 tests per
variant, 0 failures** (84 baseline of 1.3.1, with the 6 counter-routing
tests replaced by 7 treasury-funded tests and 11 new directive tests).

- **A-1 REDIRECTED — treasury-funded exchange:** `sellIndustryGoods`
  now buys goods with the COMPANY's own treasury money at the listed
  prices (price table + rate incl. blessed premium unchanged); the
  1.3.1 Jobs-counter routing is REMOVED from the sell path. No money
  is created: seller's gain = company's expense, the state tax slice
  is taken out of the funded gross (net + tax = treasury spend,
  conserved to the cent). Short treasury = PARTIAL FILL (only as
  many items as the treasury covers; the result message reports the
  partial fill explicitly); treasury covering nothing = clean
  failure, nothing consumed. Fill math in `ExchangeMath.fundedFill`
  (the funded gross is spent in full; whole items are consumed in
  inventory order; the sub-item remainder settles as lot rounding in
  the seller's favour — goods taken never exceed value paid).
- **C-2 RESOLVED — pledgor-first escrow (supersedes F2 pro-rata):**
  §18 EQUITY pledges on listed companies escrow from the PLEDGOR's
  free holding first (CEO, then the company self-holding — the
  1.2.0 single-source behaviour), falling back to the §18 percent
  record when the pledgor is short; minorities' shares are NEVER
  drawn. The 1.3.1 percent clamp ([0,100] + float clamp) is kept.
  Pro-rata escrows in existing data migrate on load from the
  recorded per-holder source split (restore minorities, re-draw
  from the pledgor; unre-drawable shares keep their source). Live
  check at build time: NEITHER server's market.yml contains any
  escrow records — nothing to migrate live; the path is covered by
  a synthetic-data test. The audit's loot-and-default scenario now
  fails: execution takes only the pledgor's shares, minorities
  byte-identical.
- **Garnishment scope RESOLVED — investment income is garnishable:**
  `BankManager.applyGarnishment` (unchanged machinery: same
  proportion/floor, Republic carve-out in the recorded share) now
  also fires at landing for (a) dividend payments, (b) share-sale
  proceeds, (c) squeeze-out payouts — player holders only.
- **Dividends under performing §18 debt — NO CHANGE (Tyler
  confirmed):** only §8 debt blocks dividends, as built.
- **C-6 refined — inheritance before escheat:** close
  reconciliation first looks up an heir through the NPCs
  household/succession system (`NpcsHook.citizenHeir`: reflective
  scan of NPCs' public `records()` for a living child of the
  deceased — NPCs' own first-heir rule, SPEC §28.1/DeathPurse;
  NPCs 1.3.2 exposes no citizen-keyed heir method, and its
  `designatedHeirOf` is player-keyed). Heir → shares transfer to
  the heir's citizen holding (count normally from then on). No
  heir → company pool exactly as 1.3.1. Unreadable probe ⇒ no
  heir ⇒ pool; death itself is still verified via
  `citizenReceivable` before anything moves.
- SPEC amended: §12 (exchange), §18.6 (garnishment scope), §19
  header (realism directive revisits F2), §19.2, §19.6, §19.7
  (garnishment + performing-debt confirmation), §19.8
  (pledgor-first + migration), §19.14, §19.15 (estate settlement).
- No new config keys: the 1.3.1 config backfills staged at
  ~/auditfix-stage/<server>/ArgutusCompanies/config.yml remain
  valid (the bundled config.yml changes only a comment on
  `market.rate-percent`).
- Staged on the ThinkPad as `ArgutusCompanies-1.3.2.jar.new`
  (vanilla dir) and `ArgutusCompanies-1.3.2-hybrid1.jar.new`
  (hybrid dir), sha256-verified; these SUPERSEDE the staged
  1.3.1 .new jars. Not deployed, no restarts.

## Balance-audit fix pass — 1.3.1, 2026-11-27

Version **1.3.1** (vanilla) / **1.3.1-hybrid1** (hybrid), built + tested +
staged ONLY — not deployed. Closes audit findings A-1, A-2, C-1, C-2
(clamp half), C-4, C-5, C-6, C-7, C-8. **84 tests per variant, 0 failures**
(63 baseline + 21 new regression tests).

- **A-1:** `sellIndustryGoods` routes the sale gross through ArgutusCore's
  shared Jobs daily counter via a reflective probe on the Jobs module
  (`CoreHook.routeThroughCounter`); only counter-allowed money is paid,
  overflow flips to banked skill XP on Core's side, and the state tax
  slice is taken out of the allowed money. Fail-closed: counter
  unreachable = nothing sold, nothing paid. Split math in `ExchangeMath`.
- **A-2:** `completeContract` pays `ContractMath.fundedTotal` — Junta
  gross 1.25R only when the 0.25R premium withdraw succeeds (it funds
  the above-escrow slice); on failure the acceptor gets base R exactly.
  Fascist path untouched.
- **C-1:** closes sample NET (treasury − debt) into `netCloses`; the
  price reads the net average; the squeeze-out price is the MAX close
  over the window (`priceHistory`). Loan-timing and withdrawal-grind
  legs both fail their regression tests.
- **C-2 (clamp only):** `equityPercent` clamped to [0,100] at
  application, in the Loan/LoanApplication records, and the escrow
  wanted count clamped to the free float. **Draw order unchanged**
  (pro-rata) — pledgor-first is Tyler's pending ruling.
- **C-4:** `citizenBuy` refuses listings priced above
  `stock-market.citizen.max-price-multiple` (default 1.0) × settled
  book value.
- **C-5:** citizens are never a related-party controller:
  `controllerKey` falls back to the CEO on a citizen majority and the
  party key set always contains the CEO + any non-citizen majority.
- **C-6:** at each close, shares of citizens the NPCs registry reports
  dead/departed are reclaimed into the company self-holding
  (reconciliation against `citizenReceivable`, not an event hook);
  they count for no board/control/dividend purpose and can no longer
  block a delist.
- **C-7:** every published/indicative price is clamped to
  `stock-market.redemption.max-price-multiple` (default 1.5) × the
  live fundamental price (live net treasury + book lines +
  capitalised earnings at the CURRENT share count).
- **C-8:** machine traders price on BOOK only — `settledBookPrice`
  over settled net closes; the settled-earnings exit is deleted.
- Config backfill staged per server (live configs lacked the whole
  `banking:` §18 and `stock-market:` §19 blocks).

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

---

## 1.3.16 pre-migration tail (2026-12-02, staged-tail/)

The cross1 re-audit's carried items, cleared before the
migration window. Version stays 1.3.16 / 1.3.16-hybrid1;
config byte-identical (cross-server.enabled still false - the
flag flips at migration, not here). Suites **276/276 per
variant** (265 fix-wave + 11 new pins).

- **S2 - payout drain crash safety.** The drain no longer pays
  then deletes. Per intent: read the payer-side balance, journal
  a payout CLAIM (`payout-claims/<server>/<uuid>.yml`, full
  payload + balance-before), delete the intent (the commit),
  pay, clear the claim. A failed pay releases the claim and
  restores the intent under its original UUID. Claims left by a
  crash reconcile before any new payment via
  `CrossServerMath.payoutClaimVerdict` (STALE_CLAIM /
  ALREADY_PAID / PAY_NOW). Related half: dividend intents are
  now funded before they are written (withdraw first; a failed
  write refunds the treasury in full) at both the citizen and
  faction sites in `payDividends`.
- **S5 - pin 18 GUI parity.** Menus resolves typed company
  names through `nameMatches` (new `typedCompanyMatches`
  helper: loan-sale buyer, credit lookup, deposit/withdraw bank
  pick) with the text leg's ambiguity refusal, and renders
  company names through `displayNameOf` at all 60 display sites.
  One mirror fix on the text leg: `bank credit` resolved its
  company leg by first-match `byName`; it now goes through
  `nameMatches` with the same refusal (faction fallback on zero
  matches preserved).
- **N1.** `CompanyManager.setHq` opens with
  `sharedRefusalOrNull()` like its sibling acts - a degraded
  HQ move refuses instead of being converged away at recovery.
- **N2.** `CompanyManager.refreshCompany` skips the absorb when
  `bookSync.companyDirty(...)`, mirroring
  `MarketManager.refreshListing`'s guard.

Class diff vs staged-cross1 (both variants, same shape): real
changes confined to CompanyManager, MarketManager,
CompanyCommand, Menus, CrossServerMath (+ new
CrossServerMath$PayoutClaimVerdict), SharedRecordStore;
MarketManager$1 differs only by the compiler's switch-map for
the new enum; the other $1/inner classes are javap-identical
renumbering noise. SharedBookSync / RecordCodec untouched.
