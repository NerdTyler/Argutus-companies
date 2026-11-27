# ArgutusCompanies — SPEC (LOCKED 2026-11-27)

Separate Bukkit/Paper plugin (NOT part of ArgutusFactions). Two build variants
like the other house plugins: hybrid (MC 1.21.1 / Youer) + Paper 26.3.
Dependencies: Vault (treasury via DivinityEconomy), ArgutusFactions API
(territory owner + government type lookups), ArgutusCore (job identity for
industries), BlueMap (HQ markers), MC Bridge event feed (theater).
Companies are a parallel layer to factions: a player can belong to a faction
AND a company at once.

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
  charter revocation; nationalization (seize treasury + land) at the extreme.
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
  nationalize (Fascist — full seizure of treasury + land; extreme,
  long cooldown), declare trade unholy (Theocracy — suspends that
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
  the market earns a small % more.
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
  market rate % · /company home cooldown · company tier thresholds (§12).

## 16. Interface mandate (Tyler, 2026-11-27)
**All management is GUI-driven.** Every player-facing management flow —
company and government alike — must be completable through in-game
inventory menus (`/company` hub; `/faction` hub in ArgutusFactions).
Commands remain functional underneath for console/RCON/admin, and menu
clicks call the same service layer. Destructive or irreversible actions
(pushout, dissolution, seizure, nationalization confirmations) require
an explicit in-menu confirmation screen. Long lists (members, claims,
contracts) paginate. No new external dependencies.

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
(BlueMap + bridge announcements).
