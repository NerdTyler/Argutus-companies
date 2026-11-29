# ArgutusCompanies — SPEC (LOCKED 2026-11-27)

Separate Bukkit/Paper plugin (NOT part of ArgutusFactions). Two build variants
like the other house plugins: hybrid (MC 1.21.1 / Youer) + Paper 26.3.
Dependencies: Vault (treasury via DivinityEconomy), ArgutusFactions API
(territory owner + government type lookups), ArgutusCore (job identity for
industries), BlueMap (HQ markers), MC Bridge event feed (theater).
Companies are a parallel layer to factions: a player can belong to a faction
AND a company at once.

## 1.3.3 audit-fix note (2026-11-28)

Built + tested + staged only, not deployed. HIGH-8: the dead
Jobs-counter seam in `CoreHook` is RETIRED (no caller existed; the
treasury-funded exchange of §12/1.3.2 is the only sell path). HIGH-1:
Core/Factions/NPCs hooks follow the NPCs 1.4.2 transient-never-cached
discipline. LOW-6: a failed state-tax treasury deposit on an exchange
sale refunds the slice to the company treasury (never destroyed).
LOW-7: garnishment draws stack from the landing remainder
(`BankMath.garnishmentDraws`); garnishment SHARES and the R10 Republic
carve-out are unchanged. MED-15: Companies-side contract completion
verified escrow-exactly-once (state-guarded); the unguarded reflective
completion entry point lives in ArgutusNPCs and is that lane's fix.
LOW-8/MED-8: prompt saves after Vault/ledger legs on the market trade,
squeeze-out and garnishment paths; all stores save atomically
(temp + rename). LOW-13: pom/plugin.yml aligned at 1.3.3. Full detail
in BUILD_LOG.md.

## 1. The company
- A player founds a company (name) and becomes its **CEO**.
- Roles: **CEO** (owner powers) · **Board members** (appointed by the CEO,
  capped — config) · **Employees** (hired by CEO/board).
- One company membership per player. Membership is independent of faction
  membership (dual layer).
- **Treasury:** company bank via Vault. CEO/board can pay wages manually.
  Founding cost: config (default TBD).

## 2. Land
- Companies claim chunks in the company name; per-chunk upkeep is paid from
  the company treasury.
- One claim is designated the **HQ**; all other claims are **operations**.
- No overclaim/conquest between companies: company land is lost through
  debt takeover (§8), eviction, or state seizure — not war.

## 3. Tenancy (company land inside faction land)
- A company may claim inside a faction's territory ONLY with that faction's
  active permission (per-company grant by faction leadership).
- Nested claims remain company land: company pays upkeep, company controls
  building. The faction is landlord, not owner.
- **Revocation = eviction with notice:** permission pulled → nested claims
  get a grace period (default 7 days) to wind down, then lapse to plain
  faction land.
- **Territory changing hands resets the deal:** if the land's faction owner
  changes (conquest/overclaim), tenancy does not transfer — the company
  needs the new owner's permission (same grace period).

## 4. Board pushout (governance)
- Any board member may call a pushout vote naming a successor from the board.
- **Majority of the board** passes it → CEO is removed, successor takes over.
- Deposed CEO drops to employee (not kicked); can be fired normally after.
- Pushout cooldown: config (a failed/passed vote locks re-votes for a while).

## 5. Industry identity

**Corrections (added 2026-11-27, ArgutusJustice §J13):** the
industry set includes **security/corrections** — a corrections
company builds and runs PRISONS under contract to factions
(per-prisoner-per-day, standards + inspection, deaths-in-custody
publicity; the company holds bodies and NEVER sentences — see
Justice SPEC §J13 for the full model, its constitution gates, and
the nationalization interlock: a corrections company is a normal
§17 target).
- A company declares an **industry** aligned to an ArgutusCore job
  (mining, logging/forestry, farming, security, …).
- Members performing that job's work **on company land** receive a small
  bonus (config %, deliberately small — identity, not power creep).
- Industry can be changed by the CEO with a cooldown (config).

## 6. Contracts (the interactivity engine)
- A public **contract board**: factions, companies, and players post jobs
  with escrowed payment (funds held by the plugin until completion):
  delivery quotas (item × amount), land clearing, construction, guard duty.
- Companies (and individuals, if the poster allows) **bid / accept**;
  completion criteria are checked by the plugin where mechanical
  (deliveries into a contract chest, blocks cleared in an area) and by
  poster confirmation where not.
- On completion, escrow pays the performing company's treasury (or the
  individual). On expiry/failure, escrow refunds the poster.
- This is the system that makes "hired by the Imperium" a transaction.

## 7. Government power over companies (via ArgutusFactions)
The government type of the faction owning the land a company sits on sets
the state's power over it. **HQ government** holds charter-level powers
(charter grant/revoke, nationalize, collectivize). **Operations governments**
hold local powers only (taxes/tribute, audits, suspension).

- **Fascist** — corporatism: state charter required; state directives;
  charter revocation; nationalization at the extreme — but even the
  Fascist state files a case (§17): decree-authorized, compensated in
  state bonds by default. The old instant seize-and-disband is gone.
- **Monarchy** — royal charter, personally granted/revoked; royal taxes;
  can grant a trade monopoly (only chartered company in a trade).
- **Junta** — operates at the regime's pleasure; military requisition of
  company land/stock during "emergencies."
- **Theocracy** — clerical licensing; tithes instead of taxes; a trade can
  be declared unholy (operations suspended).
- **Feudal** — companies are vassals: land held from the lord, owed service
  and dues; break fealty → lose the land.
- **Warband** — no law, just tribute: pay the cut or be raided.
- **Technocracy** — power by audit: compliance/efficiency checks gate claim
  expansion; failed audits freeze operations.
- **Republic** — fixed rules both ways: taxes/regulation by law, but
  companies have rights — no arbitrary seizure; eviction only via the full
  grace process.
- **Collective** — private companies barely tolerated: the workforce can
  vote to collectivize a company in its borders (state-run pushout).
- **Oligarchy** — inversion: state power over companies is minimal;
  companies are the power.
- **Anarchist** — no state power at all: no permission regime, no charters,
  no taxes. Tenancy does not apply inside anarchist borders; companies
  exist purely by agreement.

### Company climate — what companies GET (the other side of §7)
Balance axis (Tyler, 2026-11-27): **control buys safety and state money;
freedom buys margin and autonomy.** Every government offers companies a
defined deal; no government is strictly best — where a company
incorporates its HQ is a strategic choice.
- **Fascist** — guaranteed state contracts (chartered companies get
  first call on faction contract postings) **at state-set rates —
  cheaper pay** (the money is made in volume, subsidy, and safety,
  not in the rate) + subsidized claim upkeep + state protection
  (attacking a chartered company is attacking the state). You are
  fed, safe, and owned.
- **Monarchy** — monopoly grants (exclusive trade rights in a good) +
  royal patronage (contract preference) + a charter that is stable
  while royal favor holds.
- **Junta** — lucrative military supply contracts + requisitions are
  compensated at above-market rates (eventually) + army protection.
- **Theocracy** — faith premium (sales bonus on blessed/approved
  goods) + steady pilgrim contract flow + sacrilege deterrent
  (attacking a blessed company carries religious penalties).
- **Feudal** — land grants (cheap claims from your lord) + the lord's
  protection (his forces answer raids on vassals) + secure hereditary
  tenure while fealty holds.
- **Warband** — tribute is the ONLY cost: no other taxes, no rules,
  total operational freedom + the warband itself can be hired as
  muscle + a share of plunder for companies on raids.
- **Technocracy** — certified companies get real efficiency boosts
  (stronger industry/crew bonuses) + cheaper operations
  (infrastructure) + meritocratic contract allocation (best bid wins).
- **Republic** — legal certainty: charters cannot be revoked
  arbitrarily, property rights enforced, contract disputes resolved
  by law (escrow enforcement) + open competition (no state monopolies
  blocking entrants).
- **Collective** — the workforce is the company: amplified crew bonus,
  wages distributed to all members (no CEO extraction), steady state
  work orders.
- **Oligarchy** — near-zero taxes + no charter needed + market
  monopolies are legal (cornering is a right) + big companies' CEOs
  hold direct influence over state decisions.
- **Anarchist** — zero taxes, zero permission, zero paperwork: the
  maximum freedom set. And zero protection, zero enforcement —
  everything is permitted, nothing is guaranteed.

### How the government layer works mechanically
- **Passive modifiers (always on, no commands):** each territory's
  government sets the rates a company feels there — company tax /
  tribute / tithe on market sales, claim-upkeep subsidy (Fascist),
  sale premiums (Theocracy faith premium), and the zero-rates of
  Oligarchy/Anarchy (nothing is charged because nothing is levied).
- **Granted statuses (tracked by the plugin):** charter (Fascist /
  Monarchy — required to HQ there; revocation starts eviction),
  monopoly grant (Monarchy — rivals of that industry cannot claim or
  sell in the territory), blessing (Theocracy), vassalage (Feudal —
  the lord issues the company's claims), certification (Technocracy —
  audits run on a timer; certified = efficiency boosts, failed =
  frozen expansion).
- **Government actions (faction-leadership commands, with costs and
  cooldowns):** requisition (Junta — seize company stock/land,
  compensation auto-paid from the faction treasury at the set rate),
  nationalize (a staged CASE, §17 — grounds, freeze, cure window,
  per-government authorization, four forms; the government table in
  §17.3 says who may authorize and what compensation is owed),
  declare trade unholy (Theocracy — suspends that
  industry's operations), collectivize vote (Collective — the §7
  state-run pushout), eviction (revoke tenancy permission, §3).
- **State money moves through contracts:** governments spend via the
  contract board (§6) — postings funded from the faction treasury and
  flagged as state contracts. Chartered companies get a first-accept
  window (Fascist — at cheaper state rates), patronage preference
  (Monarchy), premium rates (Junta military postings). Republic
  postings are open to all with guaranteed escrow enforcement.
- **The HQ is the anchor:** charter-level powers and climate follow
  the government of the HQ's territory; operations feel only the
  local government's passive rates. Moving the HQ = re-incorporating
  under a new government (cost + cooldown) — the strategic lever.

### Balance notes (audit, 2026-11-27)
- **Costs are money-side first.** On a friendly server, danger-based
  downsides (raids, requisitions) are soft — they rarely fire. The
  binding costs are therefore economic: tax/tribute rates, contract
  pay rates, subsidy presence/absence, market access. Freedom
  governments win on margin but receive NO state contract flow,
  subsidy, or charter privileges anywhere; control governments tax
  the margin but feed companies work and protection.
- **Monopolies expire** (config duration) and a crown may hold only
  one active monopoly per good — the Monarchy grant is the strongest
  single economic perk and must not be permanent.
- **Technocracy certification boost stays small** — it is the only
  direct efficiency buff in the table and the likeliest meta pick;
  its friction is the audit cycle, not the size of the prize.
- **Asymmetry is intended:** the Collective is the best place to be
  an *employee* and the riskiest place to be a CEO; the Republic's
  certainty reads weak until the first nationalization lands
  elsewhere. Labor and capital should not want the same map.

## 8. Debt & hostile takeover
- Missed upkeep does NOT lapse claims immediately: the company enters
  **debt** (amount owed accrues; claims frozen — no expansion, industry
  bonus off).
- While in debt, a rival company or the landlord faction may **buy the
  debt** for its face value: the buyer seizes the HQ (HQ claim + treasury
  control transfer; the company survives as a subsidiary in name only —
  CEO replaced by the buyer's appointee) OR the buyer may dissolve it
  (claims lapse, remaining assets transfer).
- Paying off the debt before a buyout restores good standing.

## 9. Strikes
- Employees may declare a **strike** (majority of non-board employees):
  company perks pause (industry bonus off, claim build-protection for
  non-strikers unchanged) and a wage demand is tabled.
- Resolution: the CEO/board meets the demand (treasury pays a settlement),
  fires the strikers (they're out; fired strikers can't rejoin that
  company for a config cooldown), or the strike collapses after a config
  duration.
- Strikes are public theater (§11) — everyone sees who's striking.

## 10. Corporate espionage
- **Intel mission:** reveal a rival company's treasury balance, roster,
  claim count/locations.
- **Treasury siphon:** steal a percentage of a rival's treasury, with
  attribution risk (mirrors Factions espionage resolution).
- **Mole:** an employee secretly loyal to another company (mirrors the
  Factions infiltrator pattern).
- Counter-play hooks: none in initial scope beyond attribution risk;
  a Security role/upgrade is a possible later phase.

## 11. Theater (public presence)
- Company **HQs appear on BlueMap** (marker with company name).
- The MC Bridge posts company events to #general-chat: foundings,
  pushouts, strikes, takeovers, nationalizations, evictions, collectiv-
  izations. Big moments are server stories, not silent log lines.

## 12. Membership perks (why join a company)
Most perks are treasury-funded or land-gated: a broke shell company
provides almost none of them. Perks are earned, not free.
- **Payday wages:** the CEO sets an automatic salary paid from the
  treasury on a schedule (config interval). Dry treasury = no pay —
  and unpaid crews are how strikes (§9) start.
- **Protected land:** company claims are member-only build/break.
  Your HQ is actually safe.
- **Company storage:** a shared vault at the HQ that members can
  deposit into and withdraw from (roles can gate withdrawal).
- **HQ return:** /company home teleports a member to the HQ
  (config cooldown).
- **Crew bonus:** members performing job work near company-mates
  earn a small job-XP boost (stacks with, and is separate from, the
  industry bonus in §5). Rewards playing together over solo grinding.
- **Market rate:** selling goods of the company's industry through
  the market earns a small % more. **The exchange is a real
  purchase (audit A-1, as redirected by Tyler's realism directive,
  2026-11-27 23:37 EST — "fix the bugs, keep it as realistic as
  possible"): the company buys the goods with its OWN treasury
  money at the listed prices; no money is created — the seller's
  gain is the company's expense, and the state tax slice is taken
  out of the funded gross (transfers only, conserved to the
  cent). A treasury that cannot cover the full sale fills
  PARTIALLY — only as many items as it covers are bought, and the
  result reports the partial fill explicitly; a treasury that
  covers nothing buys nothing and the sale fails cleanly.** (This
  replaces the 1.3.1 routing of exchange income through the Jobs
  daily counter, which is removed.)
- **Death cover:** the company treasury pays members' faction
  respawn fee automatically (if funds allow).
- **Company tiers:** treasury/claims milestones level the company up:
  larger claim cap, slightly stronger crew/industry bonuses. A
  progression ladder for the company as a whole.

## 13. Emergent market warfare (no build)
- DivinityEconomy's market is dynamic; company treasuries are large
  enough to move it (cornering supply, dumping to crash a rival).
  This is intended emergent play. Do NOT balance it away; no mechanics
  are built for it in this spec.

## 13A. GUI mandate (Tyler, 2026-11-27)
**All company management is GUI-driven.** `/company` opens an inventory
hub; every player-facing management flow in this spec must be completable
entirely through menus: founding, roles/board management, treasury and
wages, claims and HQ, tenancy, industry, the contracts board, pushout
votes, strikes, espionage, and government-action targeting. Destructive
or irreversible actions (pushout votes, dissolution, takeover seizure,
nationalize-type confirmations on the company side) require a
confirmation screen. Long lists (members, claims, contracts) are
paginated. Text input (names, amounts) is collected via chat prompts
triggered from menu buttons. Commands remain functional underneath -
console, RCON and admins need them - but they are the fallback, not the
interface. House-style inventory framework only (the ArgutusFactions
PickMenu pattern); no new external dependencies.

## 14. Phasing
- **Phase 1 — the company itself:** founding, roles (CEO/board/employees),
  treasury + wages (incl. automatic payday, §12), claims + upkeep +
  member-only protection, HQ designation + /company home, company
  storage, tenancy (grant / revoke / grace / transfer-reset), board
  pushout, theater (BlueMap HQ markers + bridge event posts).
- **Phase 2 — work & identity:** contracts board (§6), industry
  identity (§5), crew bonus, market rate, death cover, company
  tiers (§12).
- **Phase 3 — the government layer:** the §7 power table (charter regimes,
  company taxes/tribute/tithes, monopoly, requisition, audits, suspension,
  collectivize, nationalize).
- **Phase 4 — conflict suite:** corporate espionage (§10), strikes (§9),
  debt & hostile takeover (§8).

## 15. Open knobs (config defaults, Tyler can retune)
- Board size cap · founding cost · pushout vote cooldown · tenancy grace
  days (default 7) · claim cap + per-chunk upkeep · industry bonus % ·
  contract escrow fee (default 0) · company tax rates per government
  (Phase 3) · espionage odds/costs (Phase 4) · strike duration/cooldowns ·
  debt grace + buyout terms (§8) · payday interval · crew bonus % ·
  market rate % · /company home cooldown · company tier thresholds (§12) ·
  nationalization (§17): freeze %/floor/threshold · cure-window days ·
  filing-bond % · per-form cooldowns · valuation weights · per-government
  compensation %/bond split · receivership days · seizure-risk gains,
  generosity multipliers, decay, premium/founding/relocation effects ·
  route-case thresholds (fare-abuse days, grade floor, security-loss
  window, receivership admin %, security fee %, route risk multiplier).

## 16. Interface mandate (Tyler, 2026-11-27)
**All management is GUI-driven.** Every player-facing management flow —
company and government alike — must be completable through in-game
inventory menus (`/company` hub; `/faction` hub in ArgutusFactions).
Commands remain functional underneath for console/RCON/admin, and menu
clicks call the same service layer. Destructive or irreversible actions
(pushout, dissolution, seizure, nationalization confirmations) require
an explicit in-menu confirmation screen. Long lists (members, claims,
contracts) paginate. No new external dependencies.

## 17. Nationalization — the complex state seizure (Tyler, 2026-11-27)

Nationalization is no longer a button. The live 1.x behavior — Fascist
leader, one click, treasury seized into the faction treasury, company
disbanded, 30-day cooldown — is REPLACED by a staged legal process: a
**case** with grounds, a freeze, a cure window, per-government
authorization, four forms, priced compensation, and a lasting cost to
the state that uses it (§17.6). The only survivor of the old instant
path is the Warband war-spoils seizure (§17.3), which is not a case at
all — it is war, and is priced as war.

Scope: the nationalizing faction is the **HQ-territory faction** (the
charter-level power of §7 — a state acts on companies incorporated
under it). Operations governments keep their local powers only; they
cannot open cases. Route concessions are nationalized under the same
case system with a control precondition and heavier negatives (§17.9).

### 17.1 Grounds — no case without a casus

A case must cite at least one ground, and every ground names the
existing system whose records prove it. The case file shows the
evidence summary in the GUI before filing (§17.8); a ground that
cannot be evidenced cannot be selected.

| Ground | Evidence source (existing system) | Default threshold (config) |
|---|---|---|
| Espionage / treason | §10 espionage attribution log: an attributed siphon or revealed mole tying the company (or its CEO acting for a foreign faction) to espionage against the state | ≥1 attributed event in `nationalization.grounds.espionage-window-days: 90` |
| Debt default to the state | §8 debt ledger where the creditor is the state (incl. the NPC founding loan, NPCs §18.2) | debt unpaid ≥ `grounds.debt-default-days: 7` past due |
| Tax evasion | Climate tax/tithe/tribute collection records (missed or short-paid state levies) | ≥ `grounds.tax-missed-collections: 3` missed collections OR ≥ `grounds.tax-evasion-amount: 300` outstanding |
| War-emergency critical industry | Factions war state (the state is in a declared war) + the company's industry is on the critical list (`grounds.critical-industries: [security, mining]`) | war active; no record threshold |
| Monopoly abuse | Monopoly grant record (§7) + contract board history: accepted state contracts failed/expired undelivered, or sustained pricing above the market reference while holding the grant | ≥ `grounds.monopoly-failed-contracts: 3` failures in 30 days |
| Charter violations | Government status records: failed Technocracy audits, Theocracy unholy-trade continuation, revoked charter/certification, Fascist directive defiance on record | ≥1 recorded violation in 90 days |

Governments whose identity is arbitrary power (Fascist, Junta) may
additionally file on a **bare decree ground** ("the state wills it") —
but only into the FULL form, only at the *none/token* end of their
compensation rows if they choose to underpay, and the seizure-risk
gain (§17.6) is computed at the worst generosity multiplier. Arbitrary
seizure is legal for them; it is never cheap. All other governments
require an evidenced ground, full stop.

### 17.2 Process — days, not clicks

1. **Filing + intent (public).** Leadership opens the case in the
   GUI (§17.8), picking ground + form. Filing is **public the moment
   it happens**: bridge theater (`CompanyEvents.nationalized` is
   joined by case-filed / case-dismissed / case-executed events) and
   the target is notified in full — ground, evidence, form, valuation.
   The state escrows a **filing bond** of `nationalization.
   filing-bond-percent: 5`% of the valuation (§17.4), forfeited to
   the company if the case is dismissed or the cure succeeds. Filing
   to harass is priced.
2. **Partial asset freeze (immediate, narrow).**
   `nationalization.freeze-percent: 70`% of the company treasury
   balance **above the operating floor** (floor = `freeze-operating-
   floor-days: 14` days of wages + upkeep) cannot be transferred out
   or paid to owners while the case is open. **Routine operations are
   exempt and always pay:** wages/payday (§12), claim upkeep,
   supplier and contract payments up to `freeze-daily-threshold: 200`
   per day, and all contract escrow (§17.7 — escrow is never company
   money). Workers do not starve for politics; owners cannot drain
   the treasury overnight. Those are the two rules the freeze exists
   to hold simultaneously.
3. **Notice + cure window** (`nationalization.cure-window-days: 5`;
   NPC companies: 2, §17.7). During the window the company may:
   - **Cure the ground** — pay the debt/taxes in full, submit to and
     pass the audit, make good the failed contracts. Cure = case
     dismissed, freeze lifted, filing bond forfeited to the company.
   - **Appeal** — contests the evidence; resolved by the authorizing
     body of §17.3 (a Republic appeal goes to a member vote; a
     Technocracy appeal re-runs the audit data). A successful appeal
     dismisses the case and forfeits the bond; a failed appeal closes
     the window early.
   - **Negotiate a settlement** — a fine + written compliance terms
     (recorded as charter conditions; breaching them is a charter-
     violation ground with the evidence pre-written).
   - **Relocate (capital flight is legal).** The company may move its
     tenancy/HQ out of the state's territory during the window under
     the normal tenancy rules (§3) — what it can save is what it can
     move. A company that completes re-incorporation under another
     government before authorization escapes FULL/PARTIAL (its new
     state's law now governs it); its in-territory assets remain
     reachable by ASSET-ONLY (§17.5d). The state that files slowly
     watches the prize walk — that is intended pressure on both sides.
4. **Authorization** — per the government table (§17.3). Chartered or
   certified companies raise the bar (§17.7).
5. **Execution** — the chosen form (§17.5) is applied, compensation
   is paid or bonded (§17.3), the seizure-risk index moves (§17.6),
   theater fires, and the per-form cooldown starts
   (`nationalization.cooldown-days.full: 30` · `partial: 20` ·
   `receivership: 14` · `asset-only: 21` — replacing the single old
   `nationalize-cooldown-days: 30`, which survives as the FULL value).

### 17.3 Authorization + compensation — the 11 governments

Compensation is a percentage of the §17.4 valuation, owed to the
owner of record (the CEO; board stakes, where recorded, split pro
rata and board seats extinguish). **Bonds** = the unpaid share is
issued as state debt owed to the former owners, serviced from the
faction treasury at the daily reset over `compensation.bond-days:
20` equal installments; a missed installment is state debt default —
the former owners gain a debt-buyout position against the *state's*
assets per §8's logic applied upward, and the seizure-risk index
gains +5 per default. A state that cannot service bonds should not
issue them.

| Government | Authorizer | Compensation (default) | Notes |
|---|---|---|---|
| **Fascist** | Leader decree | Book value (100% of valuation), paid **20% cash / 80% state bonds** | The corporatist seizure: total, legalistic, papered in bonds. Bare-decree ground available (§17.1). |
| **Junta** | Officer-council decree (majority of officers) | **Token 10%**, cash | The regime takes; the receipt is a formality. Bare-decree ground available. |
| **Collective** | Assembly (member) vote | **Conversion, no cash:** equity converts to co-op membership — former owners join as equal members, equity becomes their dividend stake | This IS collectivize (§7): the old collectivize vote is harmonized into this section as the Collective's FULL form. There is one mechanism, not two. |
| **Republic** | Parliamentary (member) vote, majority | **Full market value, 100%, CASH ONLY** — no bonds, no token | Mandatory. If the treasury cannot cover it at execution, the case cannot execute FULL — drop to PARTIAL (still cash) or let it lapse. Rights cut both ways. |
| **Monarchy** | Crown decree | Book value, cash **or crown bonds** (crown's choice at filing) | Personal: the crown's word is the bond's backing. |
| **Feudal** | **The host lord**, for companies in his fiefs; the **crown** may nationalize only with the host lord's consent — or override him at a loyalty cost (lord gains a grievance; +10 extra seizure-risk; the lord's own companies gain a relocation bonus away) | Customary **50%** of valuation, paid by the nationalizing lord (crown override: crown pays 100% book — overriding your own lord is done properly or not at all) | Nationalization is a *fief* right first. The split right is the Feudal row's whole identity. |
| **Theocracy** | Temple court judgment (leadership sits as the court; judgment is theater-posted) | Temple assessment, **50%** cash | **Cursed variant:** the god demands it — compensation is **absolution + token 10%**, and the judgment names the deity, not the law. |
| **Technocracy** | Efficiency tribunal | Book value, cash | The state must **prove the efficiency case with data**: the tribunal compares the company's recorded performance (contract completion rate, upkeep discipline, director stats for NPC companies, NPCs §18.3) against the state/director projection. If the state cannot show it runs the company better, the case is **dismissed at authorization** (bond forfeited, FULL-form cooldown applies). The only government that can lose its own seizure on the merits. |
| **Oligarchy** | — | — | **Cannot nationalize.** There is no sovereignty above money. The state's only routes are the market ones anyone has: debt buyout (§8) or an offered purchase at market price. Filing a case is not an available action. |
| **Anarchist** | — | — | **No state, no case.** The available tools are social: boycott, and expulsion from territory by whoever holds the land claim-by-claim. |
| **Warband** | War itself | **None (spoils)** | No process outside war. During a **declared war** against the company owner's faction, the warband may seize in-territory companies of enemy owners as spoils (the old instant path, §17.10) — no case, no freeze, no cure window, and no seizure-risk gain (it is already priced as war), but the victim faction's grievance stands in full and NPCs atrocity-adjacent consequences (worker flight, §17.7) still fire. Outside declared war a warband is just a faction with tribute — no seizure power. |

The climate gate still applies on top of the table: where the HQ
territory's climate has `seizures-allowed: false`, cases may be filed
only on the debt-default or espionage grounds, and only with the
Republic compensation rule (full market cash) regardless of the
acting government's row — some jurisdictions' firms are *nearly*
unseizable (cf. NPCs §18.5, the Republic "licensed firm"), and
"nearly" is now a defined term instead of a flavor word.

### 17.4 Valuation — what a company is worth, shown before anyone confirms

```
value = treasury × valuation.treasury-weight (1.0)
      + HQ claim × valuation.claim-book-hq (250)
      + operations claims × valuation.claim-book-ops (100)
      + company tier × valuation.tier-standing-per-tier (100)
      + invested infrastructure × valuation.infra-depreciation (0.5)
      − outstanding debt (face value, all creditors)
```

- **Treasury** counts the company's own bank only. Contract escrow
  is excluded (§17.7) and tenancy deposits held by others are
  excluded — the formula prices what the state actually gets.
- **Invested infrastructure** is the cumulative invested total
  recorded per concession (NPCs §24.7 — roads/tunnels/subways the
  company built or upgraded), depreciated at the config weight.
  A company that built the region's roads is worth more, and costs
  more to take. That is deliberate.
- The valuation readout — every line item — is displayed in the
  case file (§17.8) at filing and again at the execution confirm.
  Nobody signs a seizure they haven't seen priced.

### 17.5 The four forms (chosen at filing, confirmed at authorization)

**(a) FULL — state enterprise.** Ownership transfers to the faction.
The company **keeps operating**: same claims, same contracts, same
crew. If no player appointee is named, the NPC director runs it
(NPCs §18.3 cycle, state-enterprise conversion — the director's
employer becomes the state; its founding-loan debt, if any, is now
owed to its owner and is written into the enterprise's books as an
internal account). NPC workers keep their jobs and wages without a
gap — a FULL seizure that starves the workforce is a botched seizure
and the migration system will say so (§17.7). Former owners are
compensated per §17.3. The old behavior — treasury dumped into the
faction treasury, company disbanded — is abolished: the treasury
stays in the company as operating capital. The state gains an
enterprise and its future profits, not a one-time loot pile.

**(b) PARTIAL — controlling stake.** The state levies a percentage
(`nationalization.partial-stake-percent: 51` default — control is
the point; a minority stake is a purchase, not a case) of the
company's equity for the same % of the compensation row. The
company continues under its CEO, but the state takes: a board seat
(state appointee), a profit share equal to its stake (paid at each
payday from profits, after wages), and veto over HQ relocation and
dissolution while the stake is held. Owners keep the rest and keep
operating. A PARTIAL case may later **escalate** to FULL via a new
case citing the original ground (cure window halved — the facts
were already litigated) or settle back: the state may sell its
stake back at valuation (a privatization — same GUI, reversed).

**(c) RECEIVERSHIP — temporary stewardship.** For debt and
emergency grounds. A state appointee (or the NPC director) runs the
company for up to `nationalization.receivership-days: 30`: profits
service the debt/costs first, wages are protected (the freeze rules
apply to the receiver too — receivership is not a looting license),
expansion is frozen, and the owners' powers suspend. If the exit
targets are met (debt cleared, audit passed, upkeep current) the
company **returns to its owners**, stake-free. If they fail, the
state may convert to FULL with a fresh authorization under §17.3 —
at the valuation **as of the original filing**, so a receiver
cannot run a company into the ground and buy it cheap with the
state's own mismanagement.

**(d) ASSET-ONLY — the punishment form.** The in-territory treasury
share and in-territory claims are seized (compensated per §17.3 at
the asset share of valuation); the **charter survives**. The company
lives, may relocate its HQ, and keeps everything outside the
territory. Used when the state wants a company *out and hurt*, not
owned — and priced accordingly in seizure risk (§17.6): it is the
form most likely to be pure spite, so it is not the cheap one.

### 17.6 Consequences — seizure risk, the price of the tool

Every executed case moves the acting faction's **seizure-risk
index** (0–100, per-faction, decays `seizure-risk.decay-per-week: 5`
points/week, shown in `/f info` and the /company climate view —
every company can see exactly how dangerous every state is):

```
gain = form base × compensation generosity multiplier
  form base:  FULL 30 · ASSET-ONLY 20 · PARTIAL 15 · RECEIVERSHIP 8
  generosity: full market cash ×0.15 · conversion (Collective) ×0.3
              book cash ×0.4 · bonds ×0.6 · token ×0.85 · none ×1.0
  route cases: §17.9 multiplier applies on top
```

While the index is elevated, the world reprices the state:

- **Risk premium:** companies charge the state `seizure-risk.
  premium-percent-per-10: 5`% more per full 10 index points on
  state contracts (applied to state postings' expected bids /
  NPC director pricing; player companies see the index in the
  posting and price it themselves).
- **Fewer charters:** NPC company founding probability in the
  faction falls `founding-penalty-percent-per-10: 2`% per 10 points
  (cap −50%) — entrepreneurs do not incorporate under hungry states.
- **Flight:** NPC company relocation rolls (NPCs §22) gain
  `relocation-bonus-per-point: 0.5`% per index point toward leaving,
  and NPC directors weigh the index in stay/leave decisions.
- **Grievances:** other factions gain a grievance flag against the
  seizing faction when its index crosses 50, and a second at 75
  (once per crossing per faction — being *known* as a seizer is a
  diplomatic fact).
- **Bond credibility:** a state in bond default (§17.3) cannot file
  a new case until the default is cured. Serial seizers who don't
  pay stop getting to seize.

The design intent, stated plainly: nationalization is a real tool
with a real bill attached. A Republic that pays full price barely
moves the needle (×0.15); a state that takes at token prices pays
for years in premiums, flight, and empty charter applications.

### 17.7 Defenses — what the state cannot touch

- **ESCROW IS SACRED (hard rule, no exceptions, no government
  overrides it):** funds held in contract-board escrow (§6) are not
  company assets. They are never frozen, never counted in valuation,
  never seized, in any form, ever. A state that could steal escrow
  would kill the contract economy the same week; the plugin treats
  escrow as a separate ledger the case system cannot address.
- **Chartered / certified status raises the bar:** a chartered
  (Fascist/Monarchy), certified (Technocracy), blessed (Theocracy)
  or monopoly-holding target requires one extra authorization step
  (the §17.3 authorizer must confirm twice, in separate sessions at
  least `nationalization.chartered-confirm-hours: 24` apart) and
  gains +2 cure-window days. Status is protection; that is what it
  was always for.
- **Foreign-HQ companies:** a company whose HQ sits under another
  government exposes only its in-territory assets to the acting
  state — ASSET-ONLY and RECEIVERSHIP (of local operations) are the
  only available forms. FULL/PARTIAL against a charter the state
  did not grant do not exist.
- **Player companies always get the full process.** No government,
  no ground, no form shortens a player company's cure window or
  skips its authorization. There is no instant path against a
  player. (The Warband spoils exception is war, §17.3, and is
  labeled as such everywhere it appears.)
- **NPC companies get the abbreviated process** (cure window 2 days,
  the director auto-cures if it can pay, no negotiation theater) —
  they are simpler legal persons. But their **workers are not
  simpler**: a FULL or ASSET-ONLY seizure of a local employer with
  no compensation paid to owners still lands on the workforce —
  the company's citizens read it as the state taking their jobs'
  house, and a no-compensation seizure adds `nationalization.
  dread-on-uncompensated-seizure: 1` Dread stack to the acting
  faction (NPCs §13.2) and an immediate migration roll for its crew
  (NPCs §22) at the standard rates. Mishandle the seizure and the
  state inherits an empty building.

### 17.8 GUI — the case file

Under `/company` → State Actions → **Nationalization**, a case file
screen (the §13A/§16 GUI mandate applies in full; commands mirror
under `/company gov nationalize …`):

- **Open a case:** target picker → **grounds picker**, each ground
  showing its evidence summary live (debt amount + days, attributed
  espionage events, missed collections, failed contracts) — a
  ground with no evidence is greyed out, not hidden → **form
  picker** → **valuation readout** (§17.4, line by line) →
  **compensation table for your government** (what the owners get,
  what the state owes, bond schedule if any) → seizure-risk
  projection (current index → post-case index, and what that costs
  in premium %) → informed confirm (typed risk summary, house rule).
- **Case tracker:** filed → frozen → cure window (countdown, cure /
  appeal / settlement / relocation status as they happen) →
  authorization (pending / granted / dismissed, tribunal data for
  Technocracy) → executed (form applied, compensation ledger) —
  visible to the acting leadership AND the target company's CEO/
  board, in real time. A case is a public legal object, not a
  surprise.
- **Route cases** add the route tab of §17.9.

### 17.9 Route nationalization (Tyler, 2026-11-27)

Routes — roads, bridges, tunnels, subways, and their concessions,
toll/fare rights, waystations and gatehouses (NPCs §24.5–24.8) — can
be nationalized under this same case system, with one precondition
companies don't have and negatives companies don't cause.

**The control precondition (no control, no case).** A faction may
open a route case only if it **actually controls** the route by at
least one provable basis — wanting a route is not a ground:

- **(a) TERRITORY:** a majority (>50%) of the route's segments lie
  in or through the faction's claimed land (segment midpoint rule,
  NPCs §24.6).
- **(b) SECURITY:** the faction provides the route's security — its
  guard NPCs/members staff a majority of the route's
  waystations, gatehouses and escort posts. Security provision is
  tracked per segment (who staffs the posts is a recorded fact), and
  it is a real role: an operator may be *paying* the faction a
  security fee for exactly this staffing. The state that guards a
  road it doesn't own has standing over it; that is the deal it
  signed.
- **(c) COMPANY:** the faction controls the concession-holding
  company — it is a state enterprise (§17.5a), the faction holds a
  controlling stake (§17.5b), or the company is HQ-tenant in the
  faction's territory **and** holds its charter from that faction.

The case file's route tab shows all three percentages/bases with
their segment evidence before filing is enabled (`RouteControlMath`
— segment majorities are pure logic, unit-tested). If no basis
holds, the route simply does not appear as a target.

**Route grounds** (evidence rules as §17.1): war-emergency critical
link · **toll/fare abuse** — charging above the grade-adjusted fare
cap (NPCs §24.6 ladder: cap × grade factor) for ≥ `route.
fare-abuse-days: 3` days: *gouging on a ruined road is the named
abuse* · **maintenance default** — grade below `route.grade-floor:
0.4` for ≥ `route.maintenance-default-days: 7` days while toll
income was collected · **security failure** — ≥ `route.security-
loss-events: 3` caravan cargo-loss events in `route.security-loss-
window-days: 14` on segments the operator was paid to secure ·
**abandonment** — concession holder dissolved, or no maintenance
payments for ≥14 days.

**Process deltas:** the freeze applies to **toll/fare revenue** —
100% of route income diverts to a case escrow while the case is
open (released to the operator on dismissal/cure, applied per the
form on execution) — the concession company itself is not frozen
unless a company case also runs. The cure window is the operator's
chance to **repair to grade, bring fares into compliance, and
resume maintenance**, with the repair bill shown in the case file.
Authorization and compensation follow §17.3 unchanged.

**Route forms:**
- **(a) FULL concession seizure:** the state operates the route —
  NPC crews maintain it, tolls/fares flow to the faction treasury,
  and the operator is compensated on the **invested book value**
  (cumulative invested total, NPCs §24.7, at the §17.4 infra
  depreciation weight) per the §17.3 government table, bonds
  allowed. Transit agreements the route held are reviewed by the
  new owner (kept, renegotiated, or allowed to lapse at their
  notice terms — never silently voided mid-term except by war).
- **(b) RECEIVERSHIP (the disgrace form):** the state maintains the
  route and collects its tolls **until grade is restored to
  `route.receivership-target-grade: 0.8` and the recovery target —
  repair cost + `route.receivership-admin-percent: 10`% — is
  recovered from toll income**; then the concession **returns** to
  its operator. Toll revenue above the target at handback is the
  operator's. "Your road is a disgrace, we're fixing it, and you're
  paying" — the operator keeps the asset and loses face and a
  season of income.
- **(c) SECURITY TAKEOVER (lightest):** available when the ground
  is security failure alone. State guards replace operator security
  at the waystations/gatehouses; the operator keeps the concession
  and its tolls **minus a state security fee** (`route.security-
  fee-percent: 20`% of route revenue) for as long as the state
  staffs the posts. Ends by operator petition once its own security
  is demonstrably staffed for `route.security-restore-days: 7`
  straight days.

**The negatives (structural, named, and heavier than companies):**
1. **Infrastructure seizure risk.** A route case moves the §17.6
   index by the form gain × `seizure-risk.route-multiplier: 1.5`.
   While the index is ≥ `seizure-risk.infra-freeze-threshold: 40`:
   NPC companies **do not bid** on the faction's infrastructure
   requests/commissions at all, player companies see the seizure
   flag and the index on every such posting, and corridor partners'
   transport panels surface a one-click decline on the faction's
   extension requests. *Nobody builds roads for a state that steals
   roads* — this is the sentence the mechanic exists to make true.
2. **Network isolation.** On execution, every faction holding a
   transit agreement or corridor with the seizing faction gets an
   auto-flagged prompt in its transport panel to suspend it.
   Independently, caravan and migration routing (NPCs §22, §24.5)
   applies a **political-risk penalty** to routes owned by factions
   whose index exceeds `seizure-risk.routing-penalty-start: 25`:
   −`routing-penalty-percent-per-point: 1`% routing weight per
   point above the start, cap −40%. Traffic reroutes around
   dangerous states, so **a seized route's real toll income
   typically drops below the projection** — and the case file shows
   this honestly: projected income in the GUI is haircut by the
   penalty before anyone confirms.
3. **Foreign routes are international incidents.** Seizing segments
   owned by another faction (or its companies) **without a declared
   war** is an act of aggression: automatic grievance + a recorded
   **war justification** for the victim faction, and the victim's
   allies react per Factions kinship/alliance rules (transit
   suspensions, grievance sharing). During a declared war the same
   seizure is **spoils**: no case needed, no index gain — and the
   victim's grievance stands anyway.
4. **The upkeep is yours now.** Maintenance burden and public grade
   accountability transfer with the concession. A state that seizes
   a road and lets it rot wears exactly that, labeled STATE, on the
   public best-roads board (NPCs §24.5). Seizure is adopting the
   asset, not looting it.
5. **Compensation/bond debt** applies per §17.3 whenever a
   compensated form is used — route seizures are how states go into
   bond debt over a bridge.

**Interlocks:** a nationalized company's concessions transfer with
the company (§17.5a) — the new state owner inherits both the routes
and their §17.9 exposure; a route receivership does not touch the
operator company's other assets; security-takeover staffing counts
toward the (b) control basis for any *future* case, which both
sides can see coming in the route tab — hiring a faction to guard
your road is handing it standing over your road, and the GUI says
so at the contract's signing screen.

### 17.10 Worked examples (the math, on the table)

**A mid-size company.** Treasury 1,800 · HQ claim + 11 operations
claims · tier 3 · invested infrastructure 600 · debt: 500 owed to
the state, 7+ days past due (ground: debt default, evidenced by the
§8 ledger).
Valuation (§17.4): 1,800 + (250 + 11×100 = 1,350) + (3×100 = 300)
+ (600 × 0.5 = 300) − 500 = **3,250**.

- **Fascist state, FULL, bonds (its §17.3 row):** owners receive
  20% cash now = **650** from the faction treasury, plus **2,600 in
  state bonds** = 130/day for 20 days, serviced at the reset; the
  state owes 3,250 total and gains a going enterprise whose 1,800
  treasury **stays in the company** as operating capital. The 500
  state debt is extinguished into the settlement (the state does not
  pay itself). Seizure risk: FULL 30 × bonds 0.6 = **+18** → index
  18: one full 10-point band of premium (+5% on state contracts),
  NPC founding −2%, relocation bonus +9% — decaying at 5/week, gone
  in ~3.5 weeks. A working seizure, priced like one.
- **Republic, FULL, full compensation (its §17.3 row):** the vote
  passes, and the state pays **3,250 cash at execution** — if the
  treasury holds only 2,900, FULL cannot execute; the Republic
  drops to PARTIAL (51% × 3,250 = 1,658 cash for a controlling
  stake) or lets the case lapse. Seizure risk: 30 × 0.15 = **+5**
  (rounded) — below the first premium band; the Republic's
  certainty premium is preserved *because* it paid. Owners walk
  away whole, in cash, the same day.
- **The same company, Junta, token:** 325 cash, index 30 × 0.85 =
  **+26** — two premium bands, founding −4%, and every NPC director
  on the server re-prices the Junta that week. The decree was free.
  The reputation was not.

**A decayed, gouging toll bridge (route receivership, §17.9).**
10 segments; grade **0.3**; bridge fare cap at grade 1.0 is 15
(`fares.cap-road: 10` × bridge 1.5×), so the lawful fare at grade
0.3 is 15 × (0.25 + 0.75×0.3) ≈ **7** — the operator charges **15**
(fare abuse, 5 days) and has let grade sit below the 0.4 floor for
9 days while collecting ~38/day (maintenance default). Control:
6 of 10 segment midpoints in the acting faction's land =
**territory 60%** ✓ (security staffing 30% — not needed, one basis
suffices). Case filed; toll revenue escrows. Repair bill to grade
0.8: **420**; recovery target = 420 × 1.10 = **462**. The state
resets the fare to the lawful 7, projects 30/day gross, haircuts
10% for case publicity (the §17.9 routing penalty has not engaged —
receivership gain is only 8 × 1.5 = +12 index, below the 25 start)
→ ~27/day, less 5/day maintenance = **~22/day net → ≈21 days** of
receivership, then the bridge **returns** to its operator, who
kept the asset and lost three weeks of income and all of his face.
Had he cured inside the window — repaired and repriced himself —
the case dismisses and the state's filing bond (5% of the bridge's
900 invested book = **45**) pays out to *him* for his trouble.

### 17.11 Implementation note (design only — no code in this section)

- `CompanyManager.nationalize` (the live instant path) is replaced
  by a **case manager** (case store: target, ground + evidence
  snapshot, form, valuation snapshot, stage, deadlines, bond
  escrow, compensation ledger) driving §17.2's stages off the daily
  reset + GUI actions. The old method survives as exactly two
  callers: the Warband war-spoils execution and an admin override —
  both logged as such. `CompanyEvents.nationalized` gains the case
  lifecycle events; the old single event maps to case-executed.
- **Migration of live behavior:** the `government-actions.
  nationalize-cooldown-days: 30` key becomes `nationalization.
  cooldown-days.full: 30` (value carried over); the climate
  `seizures-allowed` flag keeps its meaning and gains the §17.3
  Republic-compensation override for debt/espionage grounds. No
  live company has been nationalized under the old path in a way
  that needs data migration; if one ever is, its record is a closed
  disbandment and stays closed.
- **Phased build order:** (A) case store + grounds/evidence +
  process stages + FULL/PARTIAL for player companies, Fascist/
  Monarchy/Republic/Junta rows live, seizure-risk index stored and
  displayed (effects wired for premium + grievance only). (B)
  RECEIVERSHIP + ASSET-ONLY, remaining government rows (Feudal
  split right, Theocracy court, Technocracy tribunal data check,
  Collective conversion = the collectivize merge), bonds servicing,
  founding/relocation effects. (C) NPC-company abbreviated process
  + state-enterprise director conversion + Dread/migration hooks.
  (D) Route nationalization (§17.9) — depends on NPCs Phase 8
  transport existing (concessions, per-segment security staffing,
  invested totals), including `RouteControlMath` and the routing
  political-risk penalty.

## 18. Banking & loans (Tyler, 2026-11-27)

**BUILT 2026-11-27 as ArgutusCompanies 1.1.0 (staged, not yet
deployed — see BUILD_LOG.md Phase 10).** Phases A–D of §18.15 shipped
in one build. This chapter is the locked design the build follows.
It exists because the rest of the stack
already speaks debt without defining it: §17.4's valuation subtracts
"outstanding debt (face value, all creditors)," §8 runs a takeover
market in debt, and NPC companies are born owing a founding loan
(NPCs §18.2). This chapter defines the instrument all three mean.

### 18.1 The bank

- **Banking is a company industry** (§5) with a charter gate: a
  company declares industry **banking** and must hold a banking
  charter from its HQ-territory faction, under the §7 climate —
  Fascist/Monarchy/Theocracy charter or license as per their rows;
  Republic charters by law (fixed criteria, no discretion);
  Technocracy charters on audit pass; Oligarchy charters on fee;
  Collective charters co-op banks only; Warband takes its cut and
  asks nothing; Anarchist — no charter exists to need: anyone may
  lend, and nobody's charter protects them either.
- **Capital requirement:** a bank must hold minimum equity in its
  own treasury before it may lend (`banking.min-capital: 2000`,
  design default). Equity = treasury minus deposit liabilities
  (§18.7) minus outstanding loan principal is NOT subtracted —
  loans are assets; equity is what the bank's owners actually own.
- A bank is a normal company in every other respect: board,
  pushout (§4), strikes (§9), espionage (§10), nationalization
  target (§17 — a seized bank's loan book is an asset in §17.4's
  valuation at face, and its deposit liabilities transfer with it;
  the state inherits the depositors, not just the vault).
- **NPC banks and player banks live under identical law** — same
  caps, same ladder, same courts (§18.11).

### 18.2 The money question — banking creates nothing

Stated head-on, because every other Argutus system is audited on it:

- **Origination is a transfer.** A loan moves money bank treasury →
  borrower (Vault/DivinityEconomy rails, §1). No balance is minted
  at any step of this chapter. A bank can only lend money it
  actually holds: its equity plus the lendable share of deposits
  (§18.7). There is no fractional creation — the lendable-share
  rule rations existing money, it does not multiply it.
- **Interest is a transfer too.** Interest is paid out of the
  borrower's future earnings — wages, contract pay, market sales,
  taxes. System-wide, interest moves money from borrowers to
  lenders; it does not grow the supply. The honest risk is
  *concentration*, not inflation: a successful bank accumulates.
  Tyler ruled (R9, 2026-11-27): there is NO concentration lever
  — the balance audit gets no loan-book cap and no tier limit;
  a rich bank is a bank that won. Concentration is answered by
  the sinks below and by competition, never by capping success.
- **The sinks that balance the book:** origination fee
  (`banking.origination-fee-percent: 1`, burned — paid to no one);
  late penalties are split, half to the lender, half burned
  (`banking.penalty-burn-share: 0.5`); charter renewal and the
  §7 government tax/tithe rows apply to banks as to any company.
  Default write-offs (§18.6) destroy the *claim*, not currency —
  the money left at origination and stays in the world with
  whoever the borrower paid it to; the bank's loss is real and
  lands on its equity.
- **Explicitly flagged faucet — none in this chapter.** If
  DivinityEconomy's market injects currency elsewhere, that is
  Core/market territory and the closing audit's problem; banking
  adds zero faucets and this section is the citation for that.

### 18.3 Loans — the instrument

A loan is a record: **creditor** (bank, company, faction, or
player-lender under §18.10's Anarchist row), **borrower** (player,
company, or faction — §18.8 for sovereigns; citizens in §18.11),
**principal**, **rate**, **term in days**, **collateral** (§18.4),
**purpose tag** (free text, shown in the credit record).

- **Rate shape:** a per-day rate over the term, quoted and locked
  at signing as a single total: `total owed = principal × (1 +
  rate-per-day × term-days)`, repaid in equal daily installments
  (§18.5). No compounding, no variable rates, no balloon payments —
  the borrower sees the full price on the confirmation screen
  before signing, in the §17.8 spirit: nobody signs a loan they
  haven't seen priced.
- **Origination flow:** borrower applies (GUI or command, §18.12)
  → bank (CEO/board, or its director, §18.11) approves, counters,
  or declines → borrower confirms the priced terms → collateral is
  escrowed (§18.4) → principal transfers. Declines and counters are
  recorded nowhere public; only signed loans touch the credit
  record (§18.6).
- **Who may borrow:** any player personally; any company through
  its CEO/board; any faction through its leadership (§18.8).
  Personal loans to players are capped lower than company loans
  (`banking.personal.max-principal` vs `banking.company.
  max-principal`, design defaults) — a person is not a treasury.
- **Prepayment** is always allowed, in full or part, from the loan
  panel: remaining installments shrink, interest is charged only
  on days elapsed (the locked total is recomputed pro-rata — the
  borrower never pays interest on time they didn't use).
- **Refinancing / loan sales:** a bank may sell a performing loan
  to another bank at face or discount — the borrower is notified,
  terms never change. This is the credit-side mirror of §8's debt
  buyout, and the two markets read the same ledger (§18.14).

### 18.4 Collateral — pledged, escrowed, court-executed

- **Collateral types:** (a) **claims** — named company or faction
  claims pledged by ID; (b) **items** — physical items deposited
  into a collateral vault at the bank's HQ (a real chest, §12
  storage pattern); (c) **equity** — a recorded percentage stake
  in the borrowing company (the §17.5(b) stake machinery, held by
  the lender instead of the state). A defaulted equity pledge
  carries teeth (Tyler's ruling R11, 2026-11-27): on default and
  a Justice execution order, the creditor may exercise the
  pledged stake to trigger a §4 pushout and install the CEO —
  the stake is control-in-waiting, not a passive holding;
  (d) **revenue pledge** — sovereigns only (§18.8).
- **ESCROW IS SACRED applies in full (§17.7):** contract-board
  escrow (§6) can never be pledged, counted, or touched. Item
  collateral is the borrower's own property in a vault — a
  different thing from contract escrow, and the distinction is
  enforced in the data model, not by convention.
- **No self-help.** A bank NEVER seizes anything on its own
  authority — not even contracted collateral. On default (§18.6)
  the bank files in Justice and collateral executes **only on a
  court order** (Justice §J8 enforcement). Where the signed terms
  and the default are both unambiguous, Justice issues the order
  on a fast track (no trial on liability — the contract is the
  evidence), but the order is still Justice's. A bank that takes
  collateral without an order has committed a taking, and the
  borrower has a Justice case of their own. Companies hold and
  lend; courts dispose — the §J13 corrections rule, generalized:
  **companies never sentence, and banks never execute.**
- Item collateral sits in the vault for the loan's life plus the
  default window; on repayment it is released to the borrower
  automatically at the next daily cycle.

### 18.5 Servicing — the daily cycle does the work

No chores. Servicing rides the 04:00 daily reset, on the same
rails as payday wages (§12) and the NPC director cycle (NPCs
§18.3, PAY_WAGES first):

1. **Draw:** each active loan's daily installment auto-draws from
   the borrower's Vault balance (player), company treasury, or
   faction treasury. Draw order within a treasury: wages and
   upkeep first (existing priorities stand), then loan service —
   a loan never starves a payroll into a strike the lender caused.
2. **Shortfall:** if the draw fails or partially pays, the loan
   enters the missed-payment ladder (§18.6) — automatically, with
   a notice to both parties. Nobody files paperwork to start the
   ladder; the cycle starts it.
3. **Completion:** final installment drawn → loan closes, a
   completion entry lands on the borrower's credit record,
   collateral releases (§18.4).

### 18.6 The ladder — grace, penalty, default

```
missed payment
  → GRACE (banking.grace-days: 3) — no penalty; notices only.
    The borrower can cure in full from the loan panel at any time.
  → PENALTY (banking.penalty-days: 7) — penalty accrues daily on
    the missed amount (banking.penalty-rate-per-day, under the
    §18.10 caps); the loan shows DELINQUENT on the credit record.
    Cure = missed amounts + accrued penalty.
  → DEFAULT — the loan is declared in default at the next cycle:
    • a Justice case opens automatically (bank as claimant);
    • collateral execution is filed (§18.4 — court order required);
    • the borrower's credit record takes a DEFAULT entry (§18.14);
    • the unpaid balance becomes §8-tradable debt: any company or
      the landlord faction may buy it at face (or at the discount
      the bank offers) and step into the creditor's shoes —
      including the Justice case and the collateral claim;
    • unsecured shortfall (balance minus executed collateral) is
      written off against the bank's equity at case close. The
      borrower still owes it on the credit record — a future
      lender sees it — but no mechanic collects it further unless
      the debt is bought.
```

- **Company borrowers** in default also enter §8's debt state
  (claims frozen, industry bonus off) until the Justice case
  closes or the debt is cured/bought — §8 and this chapter share
  one debt state, never two parallel ones.
- **Player borrowers** in default: no imprisonment for debt —
  Justice's remedy is the collateral, the record, and wage-side
  garnishment on court order. **A server-wide floor stands under
  every faction's law** (Tyler's ruling R10, 2026-11-27): the
  DEFAULT credit entry and the server-wide credit lockout apply
  everywhere, Republics included, and court-ordered garnishment
  runs at no less than `banking.floor.garnishment-share: 0.10`
  of wages (DESIGN DEFAULT); a faction's law code may be
  HARSHER than the floor, never softer — with one carve-out:
  **a Republic may forbid debt garnishment entirely** under its
  law code/constitution, zeroing the garnishment component
  only; the record and the lockout still bind it. (Ruling
  history: R10 floor, 20:46 → Republic carve-out restored,
  20:54, both Tyler.) Bad decisions carry real consequences on
  every square of the map — in a Republic, they land as the
  record and the lockout, not the wage.
- **Garnishment scope (RESOLVED by Tyler's realism directive,
  2026-11-27 23:37 EST): investment income is garnishable.** The
  same court-ordered garnishment — same proportion, same
  server-wide floor, same Republic carve-out, drawn through the
  one `BankManager.applyGarnishment` machinery — also applies at
  the moment investment income LANDS for a player: **dividend
  payments (§19.7), share-sale proceeds (§19.6 redemption), and
  squeeze-out payouts (§19.3)**. It is an income garnishment, not
  a wage-only one; the carve-out and floor are unchanged, so a
  Republic holder whose law forbids garnishment is not garnished
  on a dividend either. (This closes audit item C-15's
  garnishment flag.)

### 18.7 Deposits — yes, with a reserve and a freeze, not a promise

**Decision: deposits exist.** A banking chapter without deposits
is a pawnshop chapter — the bank's lendable funds would be only
its owners' equity, credit would be scarce and dear, and players
would keep their money in personal Vault balances where it does
nothing. Deposits are what make a bank a server institution
instead of a rich player's side business. They are designed as
**liabilities, not escrow** — and the difference is told to the
depositor on the deposit screen, in plain text.

- Any player, company, or faction may hold a **deposit account**
  at a bank. Deposits earn a deposit rate set by the bank (may be
  zero), paid from the bank's earnings at the daily cycle — a
  transfer, per §18.2.
- **Reserve rule:** a bank must hold liquid funds ≥
  `banking.reserve-fraction: 0.40` of total deposits at every
  daily cycle. Lendable funds = equity + deposits × (1 −
  reserve-fraction). The cycle enforces it: a bank below reserve
  after draws may originate nothing until it recovers.
- **Withdrawals** are on demand, in person at the bank's panel
  (GUI/command) — no daily chore, withdrawal is an action, not a
  schedule.
- **The run:** if withdrawal demand in a cycle exceeds liquid
  funds, the bank enters **liquidity freeze**: withdrawals queue
  in request order and pay out pro-rata at each daily cycle as
  loans service and assets liquidate; new lending halts; the
  freeze is a public event (gazette + bridge, §11 theater — a
  bank run is a server story). Depositors are paid in order from
  real money as it returns; nobody's deposit is silently deleted,
  and the bank's owners' equity absorbs losses before depositors
  take any (§18.6 write-off order applies to the bank itself).
- **No deposit insurance by default.** A chartering faction MAY
  guarantee its chartered banks' deposits from its treasury
  (a charter term, shown on the bank's climate page) — a state
  that guarantees banks owns their risk, and a guarantee call is
  a treasury event, not a print. (Tyler's ruling R8, 2026-11-27:
  confirmed — realistic opt-in only; no server-level guarantee
  exists.)

### 18.8 Sovereign borrowing — war loans and the limits of remedy

Factions borrow as factions: leadership signs, the faction
treasury services (§18.5), the purpose tag usually says *war*.

- **War loans are ordinary loans with an extraordinary debtor.**
  Nothing in Crown changes: borrowing does not reduce war
  exhaustion (Crown §C3 accrues on casualties, occupation, and
  time — money is not an input, cited not re-implemented), and a
  loan cannot buy legitimacy (Crown §C4's no-grind invariant).
  What money buys is *stuff* — mercenaries (NPCs §29), contracts,
  supplies — and the exhaustion bill for using them arrives as
  always.
- **Collateral from a sovereign** is limited to what a court could
  actually execute: named operations claims, item collateral, and
  **revenue pledges** — a contracted percentage of a named income
  stream (market tax share, contract income) routed to the
  creditor at the daily cycle until the loan closes. The
  capital/HQ claim is unpledgeable BY DEFAULT — but the floor is
  the faction's to waive (Tyler's ruling R12, 2026-11-27): by a
  formal waiver act — a leadership act recorded on the faction's
  credit record and in the Annals, per-loan and irrevocable for
  that loan's life — a desperate faction may pledge its capital
  claim in exchange for a lower rate, and a court may then
  execute against it like any other pledged claim. A faction
  still cannot pledge its existence: no collateral reaches
  leadership, membership, or the faction's charter, waiver or no.
- **Sovereign default** — designed honestly: the creditor cannot
  foreclose a state. Remedies, in full: (1) execution against the
  *contracted* collateral only, via Justice order (§18.4); (2) a
  **Crown legitimacy ledger event** — default is recorded as a
  cause in the faction's legitimacy derivation (Crown §C4: the
  ledger is the only door, and this chapter posts an event to it;
  it adds no legitimacy API and touches no score directly);
  (3) a **grievance flag** for the creditor's faction, if any;
  (4) the credit record (§18.14) — a defaulting faction is locked
  out of new credit server-wide until the default is cured or
  settled, the mirror of §17.6's bond-default rule (a state in
  bond default cannot file §17 cases; a state in loan default
  cannot sign new loans — the two defaults also read each other:
  either one blocks both doors while it stands);
  (5) settlement — the creditor may accept restructured terms
  (longer term, revenue pledge added) recorded as a cure, not a
  completion, on the credit record.
- A faction may also be a **creditor**: faction treasuries lend
  (the NPC founding loan, §18.14, is exactly this), and a state
  enterprise bank (§17.5(a)) lends under this chapter unchanged.

### 18.9 Who may borrow — the Director rules

The Director NEVER list (NPCs §25.7) forbids overspend, and
borrowing is the one act that can look like spending money you
don't have — so this chapter defines the line exactly, for both
Directors:

- **Overspend, defined:** borrowing is overspend if ANY of these
  hold — (a) the loan's purpose is a NEVER-list act (war
  origination, nationalization funding, government change,
  purges); (b) total faction debt service after signing would
  exceed `banking.director.max-debt-service-share: 0.25` of the
  faction's trailing 7-day average daily income; (c) the faction
  holds reserves above `banking.director.borrow-reserve-floor-days:
  14` of operating costs (a Director with two weeks of reserves
  does not borrow — it spends reserves); (d) the loan would fund
  expansion (claims, foundings, projects) rather than operations.
- **NPC-faction Director (NPCs §25):** may originate a loan ONLY
  as a defensive bridge — payroll, food, or upkeep shortfall that
  the daily cycle projects within `banking.director.bridge-horizon-
  days: 3` — at or under the §18.10 caps, smallest sufficient
  principal, shortest sufficient term. It services existing loans
  in the normal cycle order (§18.5). It may never borrow to lend,
  never borrow against another faction's collateral, and a bridge
  loan that defaults is a Director-competence input (Crown §C4
  reads it) — NPC Directors that default lose mandate confidence
  exactly as the legitimacy inputs already provide.
- **Player-faction Director (NPCs §25.7 mirror):** ADVISOR —
  proposes loans in the daily briefing, signs nothing. STEWARD —
  services existing loans (already inside standing orders) and
  may CURE a delinquent loan from the treasury within its
  per-action budget cap; originates nothing. VICEROY — may
  originate within a leader-set **debt ceiling**
  (`FactionDirectorMath.withinBudget` extended with a debt-
  ceiling field: max total outstanding principal + max daily
  service share, mirroring §18.9(b)); above the ceiling it
  proposes and the leader one-click approves, exactly the
  state-company pattern (§25.8). The leader may also set the
  ceiling to zero — the default — making every loan a human
  signature. Borrowing is enforced by the same absence-test
  discipline as the NEVER list: the growth/step functions gain a
  BORROW step only inside these gates, and tests assert no
  mandate level can sign outside them.

### 18.10 Usury — the government × faith matrix hook

Interest is lawful commerce in some places, a capped utility in
others, and a sin in a few. Two authorities speak, in this order:

1. **Faith doctrine** — read from the state faith of the bank's
   HQ-territory faction via the Faith API (doctrine hook:
   `FaithDoctrine.usuryStance(faith)` returning PERMITTED /
   CAPPED / FORBIDDEN, derived from tenets — the Wealth tenet
   permits; the matrix is Faith's to populate, this chapter
   defines only the hook and the three stances, cited not
   re-implemented). FORBIDDEN means the *rate* is forced to 0:
   lending remains legal — interest-free loans, origination fees
   within cap, and collateral all still work — a bank under a
   forbidding faith runs on fees and float, and knows it before
   it charters there.
2. **Government law** — applies within the faith's stance:
   Republic sets the statutory cap by law (the config default
   until a legislature moves it); Collective caps hardest and
   may charter only co-op banks (§18.1); Oligarchy sets no cap
   (the market is the law); Theocracy — faith governs entirely,
   the government row is silent (the marriage-matrix precedent:
   where the faith speaks, the state doesn't); Fascist charters
   set the rate band as a charter term; Monarchy — the crown's
   charter names the cap; Junta/Feudal/Warband — custom and the
   strong enforce their own; Technocracy — the cap is whatever
   the audit formula last published; Anarchist — no cap, no
   enforcement, reputation is the only usury law.

The effective cap for any loan = min(faith cap if CAPPED,
government cap), rate 0 if faith FORBIDDEN — computed at signing
by `BankMath.effectiveRateCap`, shown on the application screen.
A loan signed lawfully stays lawful if the matrix later changes
(no retroactive usury — the Justice no-retroactivity rule,
§J-cited).

### 18.11 NPC banks — the director lends

An NPC company with the banking industry runs on the NPC company
director cycle (NPCs §18.3) with a lending step added after
DELIVER and before HIRE:

- **LEND** — approve queued applications that pass the bank's
  standing policy (collateralized, within caps, borrower credit
  record clean or priced) while post-loan reserves stay above
  `banking.npc.reserve-floor-days` of operating costs; decline
  the rest silently (no record, §18.3).
- **Citizen microloans:** citizens hold purses (NPCs money loop)
  and may borrow small sums from an NPC bank in their faction —
  purse-to-purse records on the same ledger, serviced from purse
  income at the cycle, capped at `banking.citizen.max-principal`
  (design default: a week's wages). A citizen default is a credit
  entry and a migration-pressure input, never a Justice case —
  courts are for amounts that matter (config floor). Player
  banks may switch citizen microloans off; NPC banks run them —
  citizens having a bank is part of what a town *is*.
- NPC banks price by the same `BankMath` as player banks, take
  deposits (§18.7), freeze in runs (§18.7), and default into
  Justice (§18.6) identically. One law, two kinds of banker.

### 18.12 Interface (Interface Law — GUI + text parity)

**GUI — the `/company` hub gains a Bank page** (visible to banking
companies; a Borrower page appears in `/company` for every company
and in `/f` for faction leadership):

- Bank page: vault overview (equity, deposits, reserve status,
  lendable funds), loan book (paginated; per-loan state incl.
  ladder stage), application queue (approve / counter / decline
  with the priced terms shown before confirming), deposit ledger,
  credit-record lookup.
- Borrower page: my loans (state, next installment, cure/prepay
  buttons with confirmation screens), apply flow (bank picker →
  amount/term → collateral picker → priced confirmation screen —
  the full total owed, §18.3, before signing), deposit accounts
  (deposit / withdraw).
- Destructive/irreversible actions (signing, collateral pledge,
  default declaration override, debt sale) require confirmation
  screens per §13A/§16. Long lists paginate. Amounts via chat
  prompt from menu buttons, house pattern.

**Text parity — every GUI flow exists as a command** under
`/company bank`, with tab completion on every argument (banks,
loans by ID, collateral claims/items):

```
/company bank open|vault|book|applications
/company bank approve <app> | counter <app> <rate> <term> | decline <app>
/company bank apply <bank> <amount> <days> [collateral ...]
/company bank loans | loan <id> | prepay <id> <amount> | cure <id>
/company bank deposit <bank> <amount> | withdraw <bank> <amount>
/company bank sellloan <id> <buyer> <price> | credit <player|company|faction>
/company bank admin … (console/RCON: force-state, audit, freeze/thaw)
```

Console/RCON reach everything, per §16; menu clicks and commands
call the same service layer.

### 18.13 Config (ALL values are DESIGN DEFAULTS — awaiting Tyler's ruling / the closing balance audit)

```
banking.min-capital: 2000            banking.grace-days: 3
banking.reserve-fraction: 0.40       banking.penalty-days: 7
banking.origination-fee-percent: 1   banking.penalty-rate-per-day: 0.01
banking.penalty-burn-share: 0.5      banking.rate-cap-per-day: 0.01
banking.personal.max-principal: 1000 banking.company.max-principal: 20000
banking.citizen.max-principal: 150   banking.max-term-days: 90
banking.director.max-debt-service-share: 0.25
banking.director.borrow-reserve-floor-days: 14
banking.director.bridge-horizon-days: 3
banking.npc.reserve-floor-days: 14
banking.floor.garnishment-share: 0.10
banking.founding-loan-rate-per-day: 0.0005
banking.founding-loan-term-days: 60
```

Interest caps especially are placeholders with a flag on them:
`banking.rate-cap-per-day` is the number the balance audit should
attack first, and no value in this block is Tyler-locked.

### 18.14 What "debt" means — the ledger §17.4 reads

This chapter's loan ledger is the single debt store for the whole
stack:

- **§17.4's "outstanding debt (face value, all creditors)"** =
  the sum of active loan principals + accrued penalties + §8
  arrears for the valued company, read from this ledger. §8
  arrears register here as zero-rate, unsecured ledger entries
  (creditor: the landlord faction) so valuation, buyout, and
  default all read one book.
- **The NPC founding loan (NPCs §18.2)** is a §18.3 loan with
  creditor = the chartering faction treasury, rate =
  `banking.founding-loan-rate-per-day: 0.0005` — a TOKEN rate
  (Tyler's ruling R13, 2026-11-27): state seed money is still
  existing taxed money (NPCs §18.2's own words), but the loan
  services real installments from day one so the credit record
  means something from a company's first day. Term =
  `banking.founding-loan-term-days: 60`, unsecured. §17.5's
  state-enterprise conversion ("founding-loan debt now owed to its
  owner") is then a creditor rename on this ledger, nothing more.
- **The credit record** lives on this ledger per borrower:
  completions, cures, defaults, outstanding defaulted balances —
  readable by any bank at application time (that visibility IS
  the enforcement), by the borrower always, and in the Justice
  records office (Justice §J9, cited). Records are permanent;
  expungement follows Justice's rule (pardon/amnesty only, §J8).

### 18.15 Implementation note (design only — no code in this section)

- New pure math: `BankMath` (installment schedule, pro-rata
  prepay recompute, effective rate cap, reserve/lendable
  computation, ladder state machine, freeze pro-rata payout) —
  unit-tested standalone like JusticeMath before any Bukkit
  wiring. Loan store + deposit store in the Companies data layer;
  servicing as a step in the existing daily-reset task, ordered
  after wages/upkeep (§18.5). Justice hook = case filing on
  default + collateral execution orders; Crown hook = legitimacy
  event post on sovereign default; Faith hook = doctrine stance
  read. MC Bridge theater: foundings of banks, defaults, freezes.
- **Phased build order:** (A) loan ledger + origination/servicing/
  ladder + personal & company loans + GUI/commands (player banks
  only, no deposits). (B) deposits + reserve + freeze. (C)
  sovereign loans + Crown/Justice hooks + Director borrowing
  gates. (D) NPC banks + citizen microloans + loan-sale market.

### 18.16 Open questions — RULING PASS 1 (Tyler, 2026-11-27)

All six questions were ruled in Ruling Pass 1 (2026-11-27
20:46 EST) and the chapter amended to match. Nothing here
remains open.

1. **Deposit insurance — RESOLVED (R8):** opt-in faction
   charter guarantee only, exactly as §18.7 drafts it —
   "realistic." No server-level guarantee exists.
2. **Interest concentration — RESOLVED, NO (R9):** the audit
   gets no lever — no loan-book caps, no tier limits. A rich
   bank is a bank that won (§18.2 amended).
3. **Garnishment — RESOLVED (R10):** a server-wide FLOOR
   exists — DEFAULT record, server-wide credit lockout, and
   court-ordered garnishment at no less than the floor share.
   Faction law may be harsher, never softer (§18.6 amended).
   **Carve-out restored (Tyler, 2026-11-27 20:54):** a
   Republic may forbid debt garnishment entirely — only the
   garnishment component may be zeroed, and only by a
   Republic; the record and the lockout still apply
   server-wide, Republics included (§18.6).
4. **Shares as collateral — RESOLVED, YES (R11):** a defaulted
   equity pledge CAN trigger a §4 pushout — on a Justice
   execution order the creditor installs the CEO (§18.4
   amended).
5. **Sovereign immunity floor — RESOLVED (R12):** the
   capital-claim floor is WAIVABLE by the faction, by a formal
   recorded waiver act, per-loan, in exchange for a lower rate
   (§18.8 amended).
6. **Founding-loan rate — RESOLVED (R13):** a TOKEN rate
   (`banking.founding-loan-rate-per-day: 0.0005`, DESIGN
   DEFAULT) so the credit record has meaning from day one
   (§18.14 amended).

## 19. The stock market (Tyler, 2026-11-27)

Tyler's order (main chat, 2026-11-27 22:09 EST): "Add it to the
program" — companies get tradable shares. The shape is Tyler's:
**valuation-priced, NOT an order book.** There is no bid/ask
matching anywhere in this chapter. A listed company's shares trade
at ONE published price derived from its fundamentals (§19.4), the
company itself is the counterparty (§19.1), and the spread is a
money sink (§19.6). Dividends pay from measured profits (§19.7).
NPC companies and faction Directors trade on the same rails at the
same price (§19.9), so the market has liquidity at any hour.
Ownership has teeth through the EXISTING governance machinery —
there is exactly ONE equity registry (§19.2) and ONE ownership
model: the registry §18.4(c) pledges against is this one.

**RULINGS PASS 2 (Tyler, 2026-11-27 22:40 EST): "npcs can be
investors, do all 3."** All three forks the 1.2.0 build left open
were ruled AGAINST the builder's keep-as-built recommendations,
and this chapter is amended accordingly: **F1** — squeeze-out
delisting is IN (§19.3): a CEO may force-buy every minority share
at the close price out of his own purse. **F2** — pledge escrows
draw PRO-RATA across all holders (§19.8), replacing the
single-source draw. **F3** — citizen investors are IN (§19.15):
NPC citizens hold shares on the NPCs plugin's own purse rails.
Built as Companies 1.3.0.

**REALISM DIRECTIVE (Tyler, 2026-11-27 23:37 EST): "fix the
bugs, keep it as realistic as possible."** This directive
REVISITS F2: a pledge collateralizes the pledgor's own stake,
not everyone's — §19.8 pledge escrows now draw PLEDGOR-FIRST
(the 1.2.0 single-source behaviour), and minorities' shares are
never drawn. The same directive resolves the garnishment scope
(investment income is garnishable — §18.6) and refines estate
settlement (inheritance before escheat — §19.15). Built as
Companies 1.3.2.

### 19.1 The pool — the company is the counterparty

- **Buy** = primary issuance: new shares leave the company's
  authorized pool, the trade value enters the company treasury.
- **Sell** = redemption: shares return to the pool, the trade
  value leaves the company treasury.
- Issuance/redemption at the published price is value-neutral by
  construction (cash and share count move together), so the pool
  needs no counterparty and never sleeps. The binding constraints
  are real ones: the authorized cap on buys, treasury liquidity
  on sells (§19.6).

### 19.2 The registry — one book of ownership

`market.yml` holds, per listed company: authorized shares,
outstanding shares, the holder ledger (holder type PLAYER /
COMPANY / FACTION / CITIZEN + id → share count; CITIZEN keys a
citizen of ArgutusNPCs by record id, §19.15), pledge escrows
(loan id → shares locked, with the per-holder source split the
pledgor-first draw took them from, §19.8), the earnings ring (§19.5),
treasury-close history,
the last close price, the dividend payout ratio, and control
bookkeeping (§19.8). **This registry is the equity registry of
the whole stack.** §17.5(b)'s stake language and §18.4(c)'s
equity pledges read and write HERE when the company is listed
(§19.8); an unlisted company has no registry and its §18 pledges
stay percent records, exactly as §18 built them.

### 19.3 Listing

- The CEO lists the company (`/company market list` / GUI). At
  listing, `stock-market.founder-shares` (default 1000) are
  issued to the CEO personally — the founder allocation; the
  pre-listing company was the CEO's whole property in governance
  terms, and the registry starts honest about that.
- Authorized shares: `stock-market.shares-authorized` (default
  10000) per company, founder shares included.
- **Pledge conversion:** any ACTIVE §18 EQUITY pledge against
  the company converts at listing — the pledged percent of the
  founder allocation moves into that loan's escrow (§19.8). No
  pledge is ever silently dropped by a listing.
- **Delisting** (F1, Rulings Pass 2 — squeeze-out IN): if the
  CEO already holds every non-escrow share, delisting is a plain
  act, as in 1.2.0. Otherwise the CEO may delist by **squeeze-
  out**: force-buying ALL minority (non-escrowed) shares at the
  last close price, **funded from the CEO's personal balance** —
  never the treasury (a treasury-funded squeeze would spend the
  minorities' own company on buying them out). If the CEO cannot
  fund the full buyback, the delist fails and nothing moves.
  Forced sellers receive the FULL close price — no spread: the
  spread is the price of choosing to trade, and a squeezed
  holder did not choose. Bought shares transfer to the CEO (they
  do not return to the pool); after a squeeze-out the company is
  unlisted with the CEO as sole free holder. The squeeze is not
  a pool trade: it is exempt from the §19.6 daily trade cap, and
  it cannot be priced by the squeezer — the price is the close
  price, which moves only at the close, only from measured
  fundamentals (§19.4/§19.5); intraday trading of any size moves
  it not at all, so there is no dip to squeeze into. Escrowed
  (pledged) shares are NOT bought out — pledges survive
  delisting per §18, and the loan book is untouched.

### 19.4 The price — fundamentals, repriced at the close only

The price is recomputed ONCE per daily cycle (the market close,
§19.10) and never moves intraday:

```
bookBase      = avgTreasury + HQ claim x 250 + operations claims x 100
              + company tier x 100                       (section 17.4 lines)
earningsValue = max(0, avgDailyEarnings) x stock-market.earnings-multiple (30)
marketCap     = max(0, bookBase + earningsValue - outstandingDebt)
price         = max(stock-market.min-price, marketCap / sharesOutstanding)
```

- **avgTreasury** = mean of the last `stock-market.earnings-
  window-days` (7) daily treasury CLOSES — never the live
  balance. A deposit must sit through closes to count.
- **avgDailyEarnings** = mean of the window's daily operating
  results (§19.5); negative averages contribute zero (a losing
  company is worth its book, not less than its book).
- **outstandingDebt** = the §18.14 read (BankStore), face value,
  all creditors.
- The claim/tier book lines are §17.4's own config values, cited
  not forked — nationalization and the market price the same
  company off the same book, plus the earnings term the market
  adds.

### 19.5 Earnings — operating result, honestly measured

Per listed company, per day:

```
operatingResult = (treasuryClose - treasuryAtLastClose)
                - netCapitalFlows - relatedPartyFlows
```

- **Capital flows are not earnings.** Noted at the choke points
  as they happen: member treasury deposits/withdrawals (§1
  treasury commands), loan principal received or repaid by the
  company (§18 servicing splits principal from interest —
  interest paid is an operating COST, interest received is
  operating revenue), share issuance/redemption/dividend flows
  (§19 itself). Everything else the stack books — contract
  payouts net of tax, wages, upkeep, deposit interest — is
  operating, because it is.
- **Related-party flows are not earnings.** A contract payout
  whose poster and acceptor share a controller (same majority
  holder, same CEO, same owner faction) is excluded from the
  acceptor's operating result. Colluding companies can move real
  money between themselves; they cannot make it COUNT.
- The ring keeps the full window; the average is the price's
  earnings memory. A one-day spike enters at 1/window strength
  and decays out day by day.

### 19.6 Trades — at the close price, spread burned

- Every trade executes at the last close price. Buyer types:
  players (personal Vault), companies (treasury; CEO/board of
  the buying company authorize), factions (treasury via the
  Factions rails; the faction leader authorizes in person, the
  Director by §19.9's step), citizens (their purse on the
  NPCs plugin's rails, acting only through ArgutusNPCs —
  §19.15; no player may trade for a citizen).
- **Spread** (`stock-market.spread-percent`, default 5): on a
  buy the buyer pays value x (1 + spread); the value enters the
  treasury and the spread is DESTROYED. On a sell the treasury
  pays out the full value; the seller receives value x
  (1 - spread) and the spread is DESTROYED. Both directions the
  spread leaves the money supply — the stack's sink discipline
  (§18.2's burned fees, generalized).
- **Redemption liquidity:** a sell fills only while the treasury
  keeps `stock-market.redemption-floor` (default 500) after
  payout; partial fills to the affordable whole shares, with the
  shortfall stated plainly. A company cannot be drained to zero
  by its own shareholders.
- **A player seller's proceeds are garnishable investment income
  (§18.6, realism directive 2026-11-27): court-ordered
  garnishment draws its share the moment the proceeds land.**
  Squeeze-out payouts (§19.3) are garnished the same way when
  they land.
- **Circuit breaker:** per holder per company per day, buys +
  sells together may not exceed `stock-market.max-trade-
  percent-per-day` (default 10) of outstanding shares.
- Pledged shares sit in escrow (§19.8) and are simply not in the
  holder's tradable balance. There is no separate lock flag to
  forget.

### 19.7 Dividends — from profits, to every holder, pro-rata

At the close, before repricing:

```
pool = payoutRatio x max(0, avgDailyEarnings)
```

- `payoutRatio` is per-company, set by the CEO within [0, 1]
  (`stock-market.dividend.default-payout-ratio` 0.5 at listing).
- The pool is clamped so the treasury keeps `stock-market.
  dividend.reserve` (default 1000) after payment, and a company
  in §8 debt pays NO dividend (creditors before shareholders).
  **Only §8 debt blocks: a company carrying a PERFORMING §18
  loan still pays dividends (Tyler confirmed, realism directive
  2026-11-27 — no change from the 1.3.1 build).**
- **A player holder's dividend is garnishable investment income
  (§18.6, realism directive): court-ordered garnishment draws its
  share the moment the dividend lands, in the same proportion as
  wages, Republic carve-out preserved.**
- Paid pro-rata per share to every holder of record — players
  to Vault, companies to treasuries, factions to faction
  treasuries, citizens to their NPCs purse (§19.15). Escrowed
  shares' dividends pay to the holders the escrow was drawn
  FROM, in the same pro-rata split (the pledge is collateral,
  not a transfer — §18.4). Rounding dust stays in the treasury; the
  sum paid never exceeds the pool. Dividends are distributions
  (capital flows in §19.5's bookkeeping), never minted, never
  counted as the payer's operating loss or the receiver's
  contract revenue — a receiving company's dividend income IS
  operating for the receiver (a holding company's business is
  holding).

### 19.8 Control — the registry meets the board

- **Board seat:** a holder at `stock-market.board-seat-percent`
  (default 20) of outstanding may claim a board seat for
  themselves or a nominee (existing board cap applies).
- **Control:** a holder above `stock-market.control-percent`
  (default 50, strictly greater) of outstanding, held
  continuously through `stock-market.control-holding-days`
  (default 1) closes, may EXERCISE control: install an
  appointee as CEO — the §4 pushout effect, executed by the
  majority owner instead of a board vote. The deposed CEO drops
  to employee (the §4 rule). Control exercise shares the §4
  pushout cooldown thereafter. A player must be the appointee
  (a company holder acts through its CEO or a named officer; a
  faction holder names a player).
- **Pledge composition (ONE model):** an §18 EQUITY pledge on a
  LISTED company escrows real shares at loan confirmation —
  pledged percent x outstanding (the percent clamped to
  [0, 100]), drawn **PLEDGOR-FIRST from the pledgor's free
  holding** — the borrowing company's CEO first, then the
  company's own self-holding (the 1.2.0 single-source
  behaviour). **Minorities' shares are NEVER drawn.** (History:
  F2, Rulings Pass 2, drew PRO-RATA across all holders; Tyler's
  realism directive, 2026-11-27 23:37 EST — "keep it as
  realistic as possible" — REVISITED F2 and restored
  pledgor-first: a borrower collateralizes his own stake, not
  his shareholders'.) If the pledgor's holding is short of the
  pledge, the escrow is partial and the §18 percent record
  remains the backstop for the shortfall, exactly as before.
  The registry records the per-holder source split: cure or
  completion restores EACH holder exactly what was drawn from
  them. Default + Justice court order + `bank
  execute` TRANSFERS the whole escrow pool to the creditor in
  this registry, and the existing R11 effect then applies:
  the creditor installs the CEO. If the transfer itself crosses
  the control threshold, the creditor's position is an ordinary
  majority with §19.8 rights — one model, no special case.
  **Migration:** escrows recorded under the pro-rata draw are
  rewritten pledgor-first on load from the recorded per-holder
  source split — minorities are restored and the same count is
  re-drawn from the pledgor; shares the pledgor cannot re-draw
  today keep their recorded source (shares are never invented).
- Escrowed shares count for NO ONE's control position while
  escrowed. Control is counted on free holdings only.

### 19.9 NPC & Director traders — liquidity with a mandate

At each close, after repricing, the exchange runs the machine
step (all trades at the close price, same spread, same caps):

- **NPC companies** (flagged `market admin npctrader`; banking
  NPCs under §18.11 are flagged automatically) invest spare
  treasury toward a diversified target: no more than
  `stock-market.npc.max-stake-percent` (default 25) of any one
  company's outstanding, spending at most `stock-market.npc.
  cycle-budget-percent` (default 5) of their treasury per close,
  selling down positions that exceed the stake cap.
- **Faction Directors** do the same from faction treasuries at
  tighter budget (`stock-market.director.cycle-budget-percent`
  default 2), under the §18.9 mandate discipline: the NEVER
  list binds (no overspend — the per-faction ceiling store,
  `market admin ceiling`, mirrors §18.9's pattern; ceiling zero
  = no Director trading for that faction), and a Director NEVER
  exercises control over a player-led company and never holds
  more than `stock-market.director.max-stake-percent` (default
  25) of one.
- **Machines price on settled earnings:** the machine step
  values a company with the window EXCLUDING the latest day.
  It will not buy above settled value at all. A pump that has
  not survived a full close in the average cannot be sold into
  machine liquidity at the pumped price.
- No machine trade ever moves the price: the price is the close
  formula, and machines trade after it is set.

### 19.10 The close — daily order

The market close rides the 04:00 cycle, AFTER §18 servicing
(§18.5's order stands: wages, then loans, then the market):
(1) sample treasury closes + operating results for every listed
company; (2) pay dividends (§19.7); (3) reprice (§19.4);
(4) run the machine step (§19.9); (5) persist. No player chore
exists anywhere in this chapter — the no-maintenance law holds.

### 19.11 Manipulation resistance — the attack brief

The balance audit is ordered to attack this formula; the
defenses are structural, and each named attack meets one:

- **Wash trading** (alts/partners cycling shares): intraday the
  price cannot move (close-only repricing), and every round
  trip pays the spread twice. A wash cycle's net is <= 0 BY
  CONSTRUCTION — proven in the unit tests, not argued.
- **Earnings pumping** (related-party contract churn): commonly-
  controlled flows are excluded from operating results (§19.5);
  what remains enters as a window average (a spike is divided
  by the window and decays), and machine buyers price on
  settled earnings only (§19.9). The pump's capital is locked
  in the pumped company the whole time.
- **Treasury round-trips** (deposit, sell into the rise,
  withdraw): the price reads averaged treasury CLOSES, deposits
  are capital flows (never earnings), the redemption floor and
  the daily trade cap throttle the exit, and the withdrawal
  reverses the average over the following window.
- **Dividend stripping:** dividends are pro-rata to ALL holders
  from measured average profits, reserve-clamped, and suspended
  in §8 debt — a controller cannot route the treasury to
  themselves without paying every minority holder their share.
- **Pledge games:** escrowed shares are untradable and count
  for no one's control (§19.8); execution moves real shares
  through a court order (§18.4), never by self-help.

Residual surface, stated honestly: a patient attacker with real
capital can hold a genuine position in a genuinely pumped
company for a full window and sell to PLAYER buyers at a formula
price the fundamentals only partly justify. The formula prices
book + measured earnings; it cannot price intent. The caps,
averages and the settled-value machine rule bound the blast
radius; the audit's job is to measure what remains.

### 19.12 Interface (Interface Law — GUI + text parity)

- **GUI:** the `/company` hub gains a Stock Market page —
  listings (every listed company, price, day change, your
  holding), portfolio (your holdings across companies), and a
  per-company market screen: buy/sell with amount prompts and
  confirm screens, and for officers the listing desk (list /
  delist, dividend ratio, pledge & control state). Controller-
  navigable like every hub page.
- **Text:** `/company market list|info|portfolio|buy|sell|
  listcompany|delist|dividend|control|boardclaim` with full
  tab completion (listed companies, amounts). Console/RCON
  admin: `market admin close|npctrader|ceiling|audit` — the
  house admin pattern (§18.12).
- **Squeeze-out parity (F1):** the delist flow shows the SAME
  squeeze quote on both surfaces before anything moves — GUI:
  the listing desk's confirm screen names the minority shares,
  holder count and the CEO's personal cost at the close price;
  text: `/company market delist` prints the quote and requires
  `/company market delist confirm` to execute. The company
  info surface (GUI head + `market info`) names citizen
  holders in aggregate (count + shares) alongside the
  controller/majority lines, so a citizen stake is visible to
  anyone inspecting the company.
- Theater: listings, control exercises and pledge executions
  post as `COMPANY_EVENT`s on the existing rails (§11).

### 19.13 Config (ALL values are DESIGN DEFAULTS — not Tyler-locked)

```
stock-market.shares-authorized: 10000    stock-market.spread-percent: 5
stock-market.founder-shares: 1000       stock-market.earnings-window-days: 7
stock-market.earnings-multiple: 30      stock-market.min-price: 0.01
stock-market.claim-book-hq: 250         stock-market.claim-book-ops: 100
stock-market.tier-standing-per-tier: 100
stock-market.dividend.default-payout-ratio: 0.5
stock-market.dividend.reserve: 1000     stock-market.redemption-floor: 500
stock-market.max-trade-percent-per-day: 10
stock-market.board-seat-percent: 20     stock-market.control-percent: 50
stock-market.control-holding-days: 1
stock-market.npc.enabled: true
stock-market.npc.cycle-budget-percent: 5
stock-market.npc.max-stake-percent: 25
stock-market.director.cycle-budget-percent: 2
stock-market.director.max-stake-percent: 25
```

(`stock-market:`, not `market:` — the §12 company exchange owns
the `market:` key and keeps it.)

### 19.14 Implementation note

New pure math: `MarketMath` (price formula, spread split,
dividend split, redemption fill, control tests, settled-value
variant) — unit-tested standalone, including the §19.11 attack
simulations as tests. Registry + earnings rings in a new
`MarketStore` (`market.yml`, BankStore's pattern). Trading,
close, dividends, machine step and control in a new
`MarketManager`, riding the existing minute tick after
BankManager. §18 integration is three hooks, no surgery: equity
pledges escrow/transfer in the registry when the borrower is
listed; loan principal flows are noted as capital; contract
completions note related-party flows. Holders in v1 were
players, companies and factions; Rulings Pass 2 (1.3.0) adds
CITIZEN holders on the NPCs plugin's rails (§19.15), squeeze-
out delisting (§19.3) and the pro-rata pledge draw (§19.8) —
the escrow bookkeeping moved onto MarketListing as a per-loan
source split so the draw/restore arithmetic is unit-testable
without Bukkit. The realism directive (1.3.2) supersedes the
pro-rata draw with the pledgor-first draw (§19.8) on the same
per-loan source-split bookkeeping.

### 19.15 Citizen investors (F3, Rulings Pass 2)

Tyler's words: "npcs can be investors." NPC citizens — persons
owned by ArgutusNPCs — hold shares in this registry like any
other holder, under a CITIZEN holder key (the citizen's record
id). The seam is drawn so each plugin keeps its own money:

- **Companies owns the registry and the trade.** It exposes a
  small public surface on MarketManager for the NPCs side:
  listed-company ids, the published price, a citizen's share
  balance, and citizen buy/sell executed through the SAME
  core trade path as every other holder — same close price,
  same spread burned, same daily trade cap, same redemption
  floor. There is no citizen lane and no citizen price.
- **NPCs owns the citizen's money.** A citizen's balance is
  their purse (NPCs §16's closed loop: wages in, spending and
  tax out) and it never leaves that plugin's store. Companies
  reaches it only through ArgutusNPCs' public citizen-purse
  API (balance / withdraw / deposit / name), reflectively, the
  house hook pattern. If ArgutusNPCs is absent, citizen rails
  report unavailable: citizen buys fail cleanly and citizen
  dividends are skipped at the close (the money stays in the
  paying treasury — nothing is ever destroyed by a missing
  rail).
- **Citizens act only through NPCs.** No player can trade,
  claim a board seat or exercise control for a citizen holder
  (authorization refuses, structurally). A citizen's stake
  counts for board/control thresholds in the registry math
  like any holding — but a citizen never exercises those
  rights in v1; a citizen majority is a fact the info surface
  shows, not a takeover that fires itself.
- **The decision to invest is NPCs-side and simple** (NPCs
  config, `citizen-investing:`): on the NPCs daily cycle, a
  citizen whose purse exceeds a savings threshold may spend a
  fraction of the EXCESS on shares of a listed company at the
  published price. Buy-and-hold: dividends land back in the
  purse at the Companies close. Citizens do not day-trade,
  do not sell in v1 (their exit is the purse waterfall /
  inheritance on the NPCs side), and never invest a purse
  they need — the threshold is the whole strategy, stated
  plainly so the audit can attack it.
- **Estate settlement — inheritance before escheat (audit C-6,
  refined by Tyler's realism directive, 2026-11-27):** at the
  close, the shares of a citizen the NPCs registry reports dead
  or departed are settled: FIRST to the citizen's heir, looked
  up through the NPCs household/succession system (NPCs' own
  first-heir rule — a living child of the deceased, §28.1's
  DeathPurse order), where they count normally for
  board/control/dividends from then on; only a citizen with NO
  heir escheats to the company pool (the 1.3.1 behaviour).
  Death is verified against the citizen registry
  (`citizenReceivable`) before anything moves, and an unreadable
  heir probe reads as "no heir" — shares are never moved on a
  guess beyond the verified death.

## Provenance
Designed in chat 2026-11-26/27 from the Armada #general-chat riffing
(all4mario's "Ecological Logging and Forestry Guild / E.L.F.", Mr.Finch's
Resurection Mining Co.): Tyler's calls — companies are a form of faction
but a SEPARATE plugin; companies get land; board can push out the CEO;
corporate espionage; tenancy inside faction land with permission;
government types hold different levels of power over companies in their
borders. Dual membership (faction + company) per Gord's recommendation,
accepted in the same conversation. Gord's additions, all accepted by
Tyler 2026-11-27: contracts board, debt & hostile takeover, strikes,
industry identity, emergent market warfare (no-build note), theater
(BlueMap + bridge announcements). §17 (complex nationalization +
route nationalization) added 2026-11-27 by Tyler's order — "add
factions ability to nationalize companies in a more complex manner"
and "factions can also nationalize routes if they have the control
over the route through security or through the company, there is a
negative to this though" — design only, not yet built; it replaces
the Phase 3 one-line nationalize described in §7/§14.
