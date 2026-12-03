# §20 — Cross-server companies + the unified stock exchange

**Tyler's order, main chat, 2026-11-30:** "Finish it all" — Wave 2,
brief 1 of 5. The company ENTITY layer (identity, treasury,
membership, shares, the exchange) becomes ONE system across the
hybrid (1.21.1) and vanilla (Paper 26.3) servers; the PHYSICAL
layer (HQ anchor, claims, chests, industry sites) stays per-server.

**Status:** DESIGN ONLY — commissioned 2026-11-30. This brief
reserves **§20** of the Companies SPEC; SPEC.md gains the section
when §20 builds. Do NOT edit SPEC.md from this brief. Live tree is
Companies **1.3.13** on both servers; this design builds as
**Companies 1.3.14** (both variants), plus one sibling seam bump
in NPCs (§20.9). Every open question in scope is DECIDED below by
recommendation and re-listed in §20.13 as a named, reversible
judgment call. No ruling is awaited.

All mechanics are grounded in the shipped code: `model/Company`
(id, name, ceo, board, employees, treasury, industry, debt,
pushout/strike state, bank flags), `model/MarketListing` (§19.2's
registry: holdings, escrows + escrowSources, earnings/treasury/
net/price rings, control bookkeeping), `store/CompanyStore`
(`companies.yml` + `contracts.yml`), `store/BankStore`
(`banking.yml`), `store/MarketStore` (`market.yml`), the §19.15
citizen API on `MarketManager` (`listedCompanyIds`, `marketPrice`,
`citizenShares`, `citizenBuy` — resolved reflectively by NPCs'
`hook/MarketHook`), and NPCs' `hook/CompaniesHook`
(`companyTreasuryWithdraw`/`companyTreasuryDeposit`, §56.5/§71).

---

## 20.1 The spine — "Shard-and-Refresh" (verbatim, all five Wave 2 briefs)

Shared state lives as **ONE FILE PER RECORD** (named by immutable
record UUID, never by name) in a shared directory both servers
bind-mount — the same mechanism as today's wallet
(DivinityEconomy userdata) and skills/races shares, which are the
proven house pattern for exactly two writers on one ThinkPad.

1. **Load-fresh-on-read:** no long-lived in-memory copy of a
   shared record; any read that judges money, membership, or
   standing loads the record fresh from disk (the renown store's
   proven rule).
2. **Atomic write:** temp file in the same directory + atomic
   rename; readers never see a torn record.
3. **Revision-checked mutation:** each record carries `revision`
   (monotonic counter) + `writer` stamp. A mutation is read-fresh
   → modify → write only if the on-disk revision still equals the
   revision read, performed under a per-record lock (lock
   directory, stale-lock steal after a named timeout, steal is
   logged). Revision mismatch = abort, reload, retry once, then
   fail the action honestly (never force-write).
4. **Single logical owner per record:** the record names its
   owner server; only the owner performs structural writes
   (create/dissolve/merge). Non-owner servers may perform the
   record's ordinary transactional writes under rule 3, or queue
   them to the owner — §20.4 says which, per record type.
5. **Money:** a shared record's treasury figure is only ever
   changed under rule 3; there is no second cached balance
   anywhere.

**Why this spine, briefly:** the two servers are two JVMs on one
host sharing a filesystem, not a network — there is no database
in the stack and none is introduced. Per-record files make the
unit of contention the unit of storage, so two servers almost
never touch the same record in the same second; revision
counters make correctness independent of clocks; atomic rename
makes a crash mid-write a non-event for readers. It is the
discipline the wallet/skills shares already survive under,
formalised.

**Failure modes (named here, designed against in §20.10):**
stale lock after a crash (timeout + steal, logged); both-servers-
claim race (lock + revision catch it; the loser aborts and
retries once, then refuses honestly); clock skew (correctness
rests on revision counters, never timestamps — timestamps are
display and staleness heuristics only); record-file loss or
corruption (nightly backup of the shared directory + the rebuild
story in §20.10); and the honest limit — **two players on two
servers transacting on the SAME record in the same second
serialize, or one retries and may be refused; they never both
silently win.**

## 20.2 What crosses, what stays — the layer split

| Layer | Crosses (shared record) | Stays local (per-server file) |
|---|---|---|
| Identity | company UUID, name, industry, founding stamp, home government (§20.5) | — |
| Money | treasury, debt (§8), wage setting, bank flags, deposit-guarantee faction | — |
| People | CEO, board, employees (+joined-at), pushout/strike/rejoin state, parent/owner links | — |
| Governance state | tenancy grants, charters, monopoly, blessing, vassalage, certification, freeze/suspension flags | the faction records themselves (Factions' half — brief 5) |
| Equity | the whole §19 registry: listing, holdings, escrows + source splits, rings, price history, control book | — |
| Physical | a holdings INDEX only (§20.3): per-server claim counts + which server holds the HQ | claim chunk lists, claim landlords, eviction deadlines, HQ/home location, company storage contents, industry sites |

**Two scope lines, drawn plainly (judgment calls J6):**

- **The contract board (§6) stays per-server in v1.** A contract's
  delivery chest, origin/destination stamp (§1.3.4) and physical
  performance are local facts; a shared board would promise
  cross-server delivery the physical layer cannot honour. A
  contract's PAYOUT still moves the one shared treasury under
  spine rule 3, from whichever server completes it. A unified
  board is a follow-on design, not a silent omission.
- **The bank book (§18) stays per-server in v1, with one
  exception.** Loans, applications, deposits and credit entries
  remain in each server's `banking.yml` — a loan is serviced by
  the server whose book holds it. The exception is §19.8 equity
  escrows: an escrow lives in the SHARED listing record, so a
  loan on either server pledges against the one registry. The
  loan's own server performs the escrow draw/restore/execute as
  transactional writes on the listing record (rule 3); the loan
  record itself never crosses. A unified bank book is likewise a
  follow-on.

## 20.3 Data model — the shared directory

```
<cross-server.shared-dir>/
  companies/<company-uuid>.yml      CompanyRecord (entity, §20.3.1)
  listings/<company-uuid>.yml       ListingRecord (§19.2 registry, §20.3.2)
  journal/<tx-uuid>.yml             two-record trade journal (§20.6.3)
  payouts/<server-id>/<intent-uuid>.yml   cross-server payout intents (§20.6.4)
  structural/<intent-uuid>.yml      structural intents queued to an owner (§20.4)
  close/<yyyy-mm-dd>.yml            market-close claim + completion stamp (§20.7)
  locks/                            per-record lock directories (transient)
```

Each server keeps, in its own plugin data folder, a LOCAL file
`companies-local.yml`: per company UUID, that server's physical
holdings — claim chunk keys, claim landlords, eviction deadlines,
HQ key + home location (only on the HQ's server), storage
contents. This is today's `companies.yml` claim/storage slice,
re-keyed to the same UUIDs. Nothing in the local file is money,
membership, or standing, so it needs no spine discipline beyond
today's atomic save.

### 20.3.1 CompanyRecord (shared, one per company)

Every `model/Company` field EXCEPT claims / claimLandlords /
evictionDeadlines / hqKey / home location / storageData, plus:

| Field | Meaning |
|---|---|
| `revision`, `writer` | spine rule 3 stamps (`writer` = server-id of last writer) |
| `owner-server` | spine rule 4 owner (§20.4) |
| `founding-server` | `hybrid` or `vanilla`; set at founding, never changes |
| `home-faction` | faction UUID read at founding (§20.5); null = homeless |
| `holdings-index` | map server-id → {claims: n, hq: bool}; a SUMMARY, written by the server that owns those physical facts whenever they change, as a transactional write on this record. Chunk lists are never copied here. |

The holdings index is the whole reference mechanism: any surface
on either server can say "14 claims on hybrid, HQ on vanilla"
from the shared record alone, while the claim lists themselves
exist exactly once, in one server's local file. The index is a
count, not money or standing, so a one-beat-stale index is a
display lag, never a correctness fault — and it is still written
under rule 3, so it is never torn.

### 20.3.2 ListingRecord (shared, one per listed company)

Today's `model/MarketListing`, whole: listed flag, authorized,
holdings (PLAYER/COMPANY/FACTION/CITIZEN keys), escrows +
escrowSources, earnings/treasury/net/price rings, last/prev
price, payout ratio, baseline bookkeeping, intraday accumulators
(capitalFlowToday, relatedPartyToday, tradedToday), controlSince,
npcTrader. Plus `revision`/`writer`. An unlisted company has NO
listing record (as today, no registry — §19.2); listing creates
it (structural write, owner only, §20.4).

### 20.3.3 What is NOT a shared record

Player wallets (already shared via DivinityEconomy — §20.6
trades ride that, unchanged), citizen purses (NPCs' store,
per-server — §20.6.4), faction treasuries (Factions, per-server
until brief 5 — §20.6.4), BlueMap markers (rendered per server
from the holdings index + local HQ), and the MC Bridge feed
(events fire from whichever server acted; the bridge already
tags origin).

## 20.4 Ownership and write classes (spine rule 4, applied)

**Owner = the HQ's server.** At founding, before any HQ exists,
the founding server is owner. Placing the HQ makes its server
the owner; **moving the HQ across servers transfers ownership**
(the move is itself a structural write, executed by the old
owner before the anchor lands, §20.4.1). Rationale: every
structural act in the locked spec — §17 nationalization, §3
eviction lapse, §8 takeover — is already keyed to HQ territory;
the record's owner should be the server where those facts live.

| Write class | Acts | Who may perform |
|---|---|---|
| **Structural (owner only)** | found, disband/dissolve (any path: CEO disband, §8 dissolution, §17 execution, debt buyout dissolution), list/delist (incl. squeeze-out), HQ move, ownership transfer, collectivize/nationalize execution | The owner server, directly. A structural act INITIATED on the non-owner server is not refused: it is written as a **structural intent** (`structural/<uuid>.yml`: act, company, actor, arguments, result channel) and the owner drains intents on its minute tick, executing through the same manager paths and posting the outcome to the bridge + the actor (mailbox message on next login if offline). The initiating player is told plainly: "Filed — executes on ‹owner server› within a minute." |
| **Transactional (either server, rule 3)** | hire/fire/board add-remove (§1.3.12 record-based — the target need not be online, on either server), pushout call/vote/tally, strike acts, wage/dividend-policy sets, treasury deposits/withdrawals, payday/upkeep charges, all §19 trades, escrow draw/restore/execute, §71/§72 acts (§20.9), tenancy/charter/status grants by a faction acting on its own server | Either server, revision-checked. The actor's own gates (role, faction rank) are judged from the fresh record + the acting server's local Factions read, exactly as today. |
| **Local physical (owning server of the facts)** | claim/unclaim, HQ anchor placement, storage, eviction countdowns | The server the land is on; it then updates the holdings index transactionally. |

**CEO change is transactional, not structural** (call J3):
pushout completion (§4) and control exercise (§19.8) install a
CEO through the same manager path from either server — they are
governance outcomes with their own gates and cooldowns, not
record creation. Dissolution is structural even when a takeover
triggers it; the §8 buyer on the non-owner server files an
intent and the seizure of the HQ executes on the owner (where
the HQ physically is, in the ordinary case the same server).

### 20.4.1 The one-company-per-player rule, cross-server

§1's rule is judged against the SHARED records: a player in a
company on vanilla is in that company on hybrid — same record,
same role, both servers' hubs show it. Founding/invite/hire
checks load the membership index fresh (a scan of shared company
records' member sets — at house scale this is the companies.yml
scan today's code already does, moved to the shared directory).

## 20.5 Home government — read at founding, anchored to the faction

- At founding, the record stores `home-faction` = the faction
  owning the territory the founder stands in (null if
  wilderness), mirroring §71's HQ/home-town reading and §17's
  HQ-territory scope.
- **The stored fact is the FACTION, not a government snapshot.**
  If that faction's government TYPE later changes (Factions'
  own revolution/transition rules), the company's home
  government is the faction's CURRENT type — §7's climate,
  §17's authorization table, §71's posture row and per-gov
  company powers all already read faction → government live;
  §20 changes none of them. A government change does not
  re-home the company, does not move its HQ, and fires no
  company-side event beyond what Factions already posts.
- **Re-homing happens only by re-incorporation:** moving the HQ
  into a DIFFERENT faction's territory (the §7 "moving the HQ =
  re-incorporating" lever, cost + cooldown unchanged) rewrites
  `home-faction` to the new HQ faction. Moving the HQ within the
  same faction, or into wilderness, leaves `home-faction` as-is
  except that an HQ placed in wilderness after having a home
  keeps the old home until a new faction HQ placement replaces
  it (a company does not become homeless by building in the
  wild — call J9).
- **Home faction dissolved:** `home-faction` is left pointing at
  the dead UUID and every home-government read falls back to
  §71's homeless rule (voluntary rows only; no charter-level
  power over the company; climate = the local territory's
  passive rates only) until re-incorporation. The stale pointer
  is history, not an error.
- **Hybrid-founded vs vanilla-founded is NOT a rule distinction**
  (call J10): beyond `founding-server` in the record (and the
  collision tag of §20.8), no gate, price, power, or surface
  treats the two differently. There is one kind of company.

## 20.6 The unified exchange

**Terminology, settled first (call J1):** Tyler's "one order
book" is §19.2's ONE BOOK OF OWNERSHIP — the registry. §19's
locked model stands untouched: **valuation-priced, company as
counterparty, NO bid/ask matching is introduced.** What unifies
is the registry itself: one listing set, one holder ledger, one
price, one price history, one close — readable and tradable from
both servers. Anyone reading "order book" as a matching engine
is reading a system §19 explicitly does not have.

### 20.6.1 Reads

`listedCompanyIds`, `marketPrice`, `citizenShares`, `isListed`,
`indicativePrice` (the §19.15 surface) become directory reads:
scan `listings/` fresh, or load the one listing record fresh.
No cache survives a read that judges money or standing. The
market list/info/portfolio surfaces on both servers render the
same book because there is only one book to render.

### 20.6.2 Trades (player / company / faction / citizen)

A trade mutates TWO shared records — the listing (holdings,
accumulators) and the company (treasury) — plus an external rail
(the buyer's/seller's wallet, purse, or treasury). Protocol:

1. **Lock order is fixed:** company record lock, then listing
   record lock (same company UUID; the type prefix orders the
   pair deterministically). No path ever locks in the other
   order, so the pair cannot deadlock.
2. Re-read BOTH records fresh under the locks; validate
   revisions; run the §19.6 rules (close price only, spread
   burned, redemption floor, daily trade cap — `tradedToday`
   now counts a holder's trades on BOTH servers, which is the
   point of unifying it).
3. Move the external leg (Vault for players — the shared wallet
   makes this server-agnostic; §20.6.4 for citizen/faction legs
   that must land on the other server).
4. Write the **journal record** (§20.6.3), then both records
   (atomic renames, revisions +1, writer stamped), then mark
   the journal COMMITTED and delete it.
5. Any failure before step 4's writes: nothing has moved except
   possibly the external leg — which is therefore always the
   leg that can be refunded in-hand, and the trade refuses with
   §19's existing refusal voices. Failure honesty is spine rule
   3's: retry once on revision mismatch, then refuse.

Citizen buys (`citizenBuy`) run this same path on whichever
server the citizen's NPCs instance calls from — the citizen's
purse debit stays NPCs-side (§19.15's seam, unchanged), and a
failed purse debit aborts before step 4, as today.

### 20.6.3 The trade journal (crash honesty for two-record writes)

Two atomic renames are not one atomic rename. A crash between
the listing write and the company write would leave holdings
and treasury disagreeing by one trade. The journal closes that:
before either write, a `journal/<tx-uuid>.yml` records
{company, listing revision-after, company revision-after, the
trade's treasury delta}. On enable, and before any close, each
server scans the journal: a journal whose target revisions are
both already on disk was fully applied (delete it); a journal
with only the listing applied is ROLLED FORWARD — the company
record's treasury delta is applied under rule 3 and the journal
deleted; a journal with neither applied is discarded (the
external leg was refunded or never moved — the journal is
written only after the external leg succeeds). Roll-forward is
idempotent because it keys on the journal's recorded
revision-after, never on re-applying arithmetic blindly.

### 20.6.4 Payout intents — money that must land on the other server

Two §19 payouts cannot always land from the paying server:

- **Citizen dividends** (§19.7/§19.15): the purse lives in the
  NPCs store of the server that citizen belongs to. A citizen
  record is per-server (NPCs SPEC §12 — NPCs do NOT cross), so
  the listing record learns a citizen's home server the first
  time `citizenBuy` is called for them and stores it in a
  `citizen-home` map on the listing record.
- **Faction-holder dividends and faction trade proceeds**: the
  faction treasury is a Factions record on ONE server (until
  brief 5 unifies factions, a faction UUID exists on exactly
  one server's Factions store).

For both, the payer writes a **payout intent**
(`payouts/<home-server>/<intent-uuid>.yml`: kind, target id,
company, amount, reason, close date) instead of paying directly.
The home server's Companies drains its payout inbox on its
minute tick and at the close: citizen intents pay through the
existing NpcsHook purse deposit; faction intents pay through
FactionsHook's treasury deposit. A drained intent is deleted; a
failed drain (plugin absent, target gone) leaves the intent in
place and retries — **money waits, it never evaporates** (the
§19.15 missing-rail rule, generalized). Player dividends pay
directly (shared Vault wallet); company-holder dividends credit
the shared company record under rule 3. Garnishment of a player
holder's proceeds (§19.6/§19.7) is applied by the server that
pays the player — for a direct Vault payment that is the paying
server, judging from ITS server's §18 book; cross-server
garnishment against a debt booked on the other server is a
named gap of the per-server bank book (§20.2), not of §20.

## 20.7 The one close

§19.10's order stands (after §18 servicing: dividends → reprice
→ machine step → persist), but it runs **ONCE for the unified
market**, not once per server.

- **Runner: the hybrid server is primary** (`cross-server.
  close-primary-server: hybrid` — the hybrid is Argutus's home
  server; MecCorp's vanilla is the friends' server). At the
  04:00 America/Detroit beat the primary claims the close by
  creating `close/<date>.yml` (atomic create-if-absent — the
  filesystem is the arbiter) with state CLAIMED, runs §19.10
  against the shared records, and stamps the file DONE with the
  per-company price summary.
- **Standby:** the non-primary server checks at beat +
  `cross-server.close-standby-grace-minutes` (default **15**):
  no close file, or a file still CLAIMED (primary died
  mid-close), ⇒ the standby claims it (stale CLAIMED is stolen
  exactly like a stale lock, and logged) and runs the close.
  A DONE file ends the matter for both.
- **Both down at the beat:** whichever server enables first
  after the beat finds no DONE file for the most recent beat
  date and runs the missed close during enable, before opening
  trading (the existing daily-cycle catch-up posture). A close
  is never skipped and never doubled: the claim file is the
  single-winner proof, and every close step is revision-checked
  against records that carry the close date they were last
  closed at — a step that sees today's date already applied to
  a listing skips that listing.
- **§18 servicing stays per-server** (each server services its
  own bank book at the beat, as today) and each server's
  CompanyManager cycles split the same way: payday/strike/
  pushout timers are OWNER-run per company (the owner server
  runs them for its companies at the beat, from the shared
  records); claim upkeep is run by the server that holds the
  claims, charging the shared treasury under rule 3 for its own
  claims only. No cycle double-fires because no cycle's input
  set overlaps another server's: ownership and physical location
  partition them.
- The Director/NPC machine step (§19.9) runs inside the one
  close, on the close runner, judging faction ceilings from the
  runner's local Factions read. A Director whose faction lives
  on the OTHER server does not trade in that close — its
  mandate book isn't readable there (named gap, §20.11; brief 5
  removes it). NPC-company traders are companies — shared
  records — and trade normally from the runner.

## 20.8 Migration — the one-time merge (offline, both servers stopped)

Pre-state (verified shape): each server has its own
`companies.yml` / `banking.yml` / `market.yml`. Companies are
keyed by UUID and a company exists on exactly ONE server, so
**the merge is a UNION, not a reconciliation** — no company's
treasury, membership, or share ledger exists in two places, so
nothing needs arithmetic to merge losslessly. What actually
collides is enumerated in step 3. MecCorp (vanilla) and any
hybrid company carry whole.

1. **Stop both servers.** Take a full pre-merge backup of both
   plugin data folders AND both local stores, timestamped,
   outside the live directories. The merge tool runs OFFLINE
   against the backups' copies; live folders are touched only
   by the final install step.
2. **Convert:** every company in either `companies.yml` becomes
   a shared CompanyRecord (physical slice → that server's
   `companies-local.yml`, holdings index built from it,
   `founding-server`/`owner-server` = its origin server —
   refined by HQ location per §20.4 — `home-faction` = the
   faction owning its HQ claim on its origin server, null if
   none). Every `market.yml` listing becomes a ListingRecord
   under its company's UUID, rings and history whole. Bank books
   stay in place, untouched, per server.
3. **Collision report (printed, before anything installs):**
   - *Company UUID collision* across the two sets: halts the
     merge (cryptographically implausible; if it fires, it is
     two copies of one company, which is a different problem).
   - *Display-name collision* between unrelated companies: the
     rule of call J4 — **both companies keep their names.** On
     unified surfaces (exchange list, company list, portfolio,
     info) a company whose bare name is shared by another is
     shown with a founding-server tag — `MecCorp [Vanilla]` —
     and ONLY colliding names carry the tag. Name-based command
     resolution that matches two companies refuses and lists
     both with tags + short UUIDs; resolution by tag or UUID
     always works. (First-registered-keeps-the-name was the
     alternative; it renames a live company out from under its
     members to settle a display question, and names were never
     keys.)
   - *Player-membership collision:* one player holding roles in
     two different companies across the two servers (impossible
     within one server under §1, possible across two). Board/
     employee collisions auto-resolve by **seniority** — the
     membership with the earlier joined-at survives; the other
     is dropped, the player is notified by bridge + login
     message, and the report lists every drop (call J8).
     **CEO collisions halt the merge for Tyler's manual call**
     during the offline window — auto-deposing a CEO by script
     is the one merge act this design will not take. Share
     holdings are property, not membership, and are NEVER
     touched by this step.
4. **Verify (zero-loss proof, printed):** per-company treasury
   sum, member count by role, outstanding shares, escrow totals
   — computed from the sources before conversion and from the
   shared records after; the merge does not install unless
   every figure matches exactly. Citizen holdings carry whole
   (citizen UUIDs are per-server NPC record ids and cannot
   collide across servers in practice; a collision here also
   halts, same reasoning as company UUIDs).
5. **Install + first boot:** shared directory bind-mounted into
   both servers (same compose pattern as the wallet share),
   both servers start on 1.3.14 with `cross-server.enabled:
   true`, and the boot log prints the shared-record census each
   server loaded. Rollback = restore the pre-merge backups and
   the 1.3.13 jars; the shared directory is new state and is
   simply unmounted.

## 20.9 Seams — what every other plugin sees

| Consumer | Seam | §20 effect |
|---|---|---|
| **NPCs — MarketHook** | `listedCompanyIds()` / `marketPrice(UUID)` / `citizenShares(UUID,UUID)` / `citizenBuy(UUID,UUID,int)` (+ designed `citizenSell`, `isListed`, `indicativePrice`) | Signatures UNCHANGED. All become fresh shared-record reads (§20.6.1); a citizen on EITHER server now sees and buys into the one market — including companies founded on the other server. NPCs needs no change for reads/buys. |
| **NPCs — citizen dividends** | payout inbox (§20.6.4) | **Sibling bump (call J16): NPCs' next train version** drains nothing itself — Companies' home-server instance pays the purse via the existing NpcsHook. NPCs changes ONLY to stamp citizen home-server on its `citizenBuy` call path if the hook grows a parameter — it does not: Companies records the CALLING server (its own server-id is not the citizen's; the citizen's home IS the server whose NPCs instance is calling, which is the server Companies is running on when called). No NPCs change required. The bump is therefore **none** — recorded here so the stage report doesn't invent one. |
| **NPCs — CompaniesHook (§56.5/§71/§72)** | `companyTreasuryWithdraw` / `companyTreasuryDeposit` / `CompanyInfo` | Same reflective signatures. Internally they become rule-3 transactional writes/reads on the shared record, callable identically from either server's NPCs instance — a §71 donation or §72 contribution judged on hybrid lands in the same treasury a vanilla surface reads. `CompanyInfo` gains the HQ-server + holdings-index fields §71's build already needs (HQ claim key exposure) sourced from the shared record + the local file of the HQ's server via the index — an NPCs instance on the non-HQ server reads the index, not the other server's local file. |
| **Factions (brief 5, unitary factions)** | tenancy grants, charters, territory reads | **Dependency flagged, Factions' half NOT designed here.** Until brief 5 lands, a faction UUID exists on one server only: a company's tenancy grant / charter from a vanilla faction is a fact about THAT faction record, judged by vanilla's Factions; hybrid's Companies can display the grant (it's in the shared company record) but cannot judge the granting faction's current government — government reads for a cross-server grant fall back to the record's stored faction id being unresolvable locally, and the surface says so. When brief 5 makes a faction one entity on both servers, every such read resolves on both servers with NO Companies change — the company record already stores bare faction UUIDs. Company land inside unitary faction land needs no §20 change for the same reason: claims stay local, landlords are already UUIDs. |
| **Justice** | garnishment (§18.6), court-ordered escrow execution (§19.8), seizure-risk reads | Registry reads are fresh shared reads from either server; escrow execution is a transactional write (§20.4). Garnishment at payout is judged by the paying server against its own §18 book (§20.6.4's named limit). |
| **Core / Races** | job identity, tier reads | No seam change. Company tier is computed from the shared record (treasury + holdings-index claim counts) identically on both servers. |
| **MC Bridge** | COMPANY_EVENT feed | Events fire from the acting server with its origin tag (existing behaviour); structural-intent outcomes fire from the owner. No bridge change. |
| **BlueMap** | HQ markers | Each server renders markers for HQs physically on it (local file), named from the shared record. No change in shape. |

## 20.10 Failure modes + recovery (the spine's list, applied)

| Failure | Behaviour |
|---|---|
| Stale lock after a crash | Lock directories carry a creation stamp; a lock older than `cross-server.lock-stale-seconds` (default **30**) may be stolen; every steal is logged with the dead lock's writer + age. Correctness never rests on the stamp — the revision check behind the lock is the real guard. |
| Both-servers-claim race (close, structural create, same-record write) | Lock + revision: one wins, the loser aborts, reloads, retries once, then refuses honestly in §19/§1's existing refusal voices. The close's claim file is create-if-absent — the filesystem picks one winner. |
| Clock skew between servers | Irrelevant to correctness (revision counters, claim files). Skew can only make a lock look stale early/late; the revision check catches any resulting race. Detroit-beat scheduling is per-server local time on ONE host — both JVMs read the same host clock. |
| Record file lost/corrupt | Load failure quarantines the file (`<uuid>.yml.corrupt-<stamp>`), logs SEVERE, and the company/listing reads as ABSENT rather than half-parsed — money is never invented from a torn read. Rebuild story: restore the single record from the nightly shared-directory backup (the backup train gains the shared dir, retention matching the servers' 3), or — for a listing only — reconstruct holdings from the escrow source splits + holder claims is NOT attempted automatically; restore-from-backup is the story, stated plainly. |
| Shared directory unmounted / unavailable at boot | Companies enables in **local-only degraded mode** (call J12): shared-record actions (trades, membership, treasury) refuse with a named message; local physical surfaces (claims display, storage) run read-only from the local file; the plugin retries the mount path on the minute tick and recovers without a restart. It never falls back to writing a private companies.yml — a forked book is worse than a refused trade. |
| Owner server down | Transactional life continues on the survivor (trades, membership, treasury). Structural acts queue as intents and execute when the owner returns; the queue is visible (`/company admin structural` lists pending intents with age). The close falls to the standby (§20.7). Nothing structural is ever executed by the non-owner "to be helpful". |
| Crash mid-trade | The journal (§20.6.3) rolls forward or discards on next enable, before trading opens. |
| Payout intent backlog (home server down for days) | Intents accumulate, amounts are final, drain is idempotent (intent UUID is the payment's identity; a re-drain after a crash mid-pay checks the intent still exists before paying — the delete is the commit). |

## 20.11 Honest gaps (named, not silent)

1. **Same-second contention is real.** Two officers of the same
   company acting from different servers in the same second will
   occasionally see a retry-refusal. That is the spine's honest
   limit, surfaced in the refusal text ("the record changed
   under you — try again"), never papered over with a force-write.
2. **Cross-server Director trading** waits on brief 5 (§20.7):
   a Director trades only in closes run on its faction's server.
3. **Cross-server garnishment** waits on a unified bank book
   (§20.2/§20.6.4): debts booked on one server don't garnish
   payouts landing on the other.
4. **Unified contract board and bank book** are follow-on
   designs, deliberately out of v1 (§20.2).
5. **Holdings index lag:** the index updates on the acting
   server's write; a claim made one second ago on hybrid may
   show stale counts on vanilla until that write lands (it lands
   in the same act — the lag is the write itself, sub-second in
   practice, but the design does not promise zero).
6. **Citizen home-server is learned, not declared:** a citizen
   who has never bought has no home stamp; their first dividend
   (possible only after a buy, or via inheritance on the NPCs
   side) — inheritance settlement (§19.15) runs on the citizen's
   own server's close participation… precisely: estate settlement
   stays a per-server NPCs-driven probe as today, executed by
   whichever server's NPCs reports the death, writing the listing
   transactionally. A dead citizen's shares never depend on the
   home stamp.

## 20.12 Config (all under `cross-server:`; defaults stated)

```
cross-server.enabled: false            # migration flips it on; false = today's per-server books, bit-for-bit
cross-server.server-id: ""             # REQUIRED when enabled: hybrid | vanilla (refuses enable if unset or duplicated by the close-claim probe)
cross-server.shared-dir: ""            # REQUIRED when enabled: path of the bind-mounted shared directory
cross-server.lock-stale-seconds: 30
cross-server.revision-retries: 1       # spine rule 3's "retry once" — config-shaped, not a second retry loop
cross-server.close-primary-server: hybrid
cross-server.close-standby-grace-minutes: 15
cross-server.structural-intent-max-age-hours: 72   # intents older than this are reported to admins, never silently dropped
cross-server.name-collision-tag: true  # §20.8's [Hybrid]/[Vanilla] display tag on colliding names
cross-server.payout-drain-per-tick: 50
```

No §19.13 `stock-market.*` value moves. No §15 knob moves.
`cross-server.enabled: false` is the pre-migration and rollback
posture: 1.3.14 with the flag off behaves exactly as 1.3.13.

## 20.13 Tests (pins for the build)

Pure-logic pins first (house pattern — the spine's arithmetic
lives in Bukkit-free classes: `CrossServerMath` / record codecs):

1. Record codec round-trip: CompanyRecord and ListingRecord
   survive serialize → parse byte-stable, revision/writer
   included; a record missing either stamp is rejected, not
   defaulted.
2. Revision gate: a mutation whose read revision ≠ on-disk
   revision writes NOTHING; retry-once succeeds when the second
   read is current; second mismatch refuses.
3. Lock discipline: a fresh lock blocks; a lock past
   `lock-stale-seconds` is stealable and the steal is logged;
   lock ordering (company before listing) is the only order the
   trade path requests.
4. Trade conservation: unified buy/sell move treasury + holdings
   + external leg to the cent (§19.6 spread burned exactly
   once), judged from records written by "the other server"
   (writer stamp differs) identically.
5. Daily trade cap counts cross-server: `tradedToday`
   accumulated by two writers serializes to the §19.6 cap —
   the second writer's over-cap trade refuses.
6. Journal: listing-applied/company-not ⇒ roll-forward lands
   the treasury delta exactly once (re-run is a no-op);
   neither-applied ⇒ discarded; both-applied ⇒ deleted.
7. Close claim: two runners, one claim file — exactly one
   close executes; a stale CLAIMED past the grace is stolen by
   the standby and the close completes; DONE is terminal.
8. Close idempotency per listing: a listing already stamped
   with today's close date is skipped by a second runner.
9. Payout intents: citizen dividend for a citizen homed on the
   other server writes an intent, pays nothing locally; the
   home server's drain pays the purse once (double-drain is a
   no-op); a missing NPCs plugin leaves the intent in place.
10. Structural queue: a disband filed on the non-owner writes
    an intent and changes NO record; the owner's drain executes
    it through the manager path; an intent for a company that
    no longer exists resolves as a reported no-op.
11. Membership: hire/fire/board acts from the non-owner server
    land on the shared record and are visible to a fresh read
    "from" the owner; the one-company rule refuses a hire whose
    target is a member in a record last written by the other
    server.
12. Home government: founding stamps the territory faction;
    a faction government-type change alters NO company field;
    cross-faction HQ move rewrites home; same-faction and
    wilderness HQ moves do not; dissolved home faction ⇒
    homeless fallbacks engage.
13. Migration converter (fixture-driven): two per-server stores
    (incl. a MecCorp-shaped vanilla company and a listed hybrid
    company with escrows) convert to shared records whose
    treasury/member/share/escrow totals equal the sources
    EXACTLY; physical slices land in the right local files;
    holdings indexes match the slices.
14. Migration collisions: a name collision yields tags on both,
    renames neither; a board-member seniority collision drops
    the later membership and reports it; a CEO collision HALTS
    with a named report and installs nothing.
15. §19.15 seam parity: `listedCompanyIds` / `marketPrice` /
    `citizenShares` / `citizenBuy` return identical results
    against the shared store regardless of which server's
    MarketManager instance is probed; citizen buys from both
    servers land in one ledger.
16. §71/§72 seam: `companyTreasuryWithdraw` from server A's
    NPCs instance and a treasury read from server B agree to
    the cent immediately after the write.
17. Degraded mode: shared dir absent ⇒ money/membership actions
    refuse with the named message, no local fallback file is
    created, and restoring the dir recovers on the tick.
18. Parity (§67 law): every §20 surface change (collision tags,
    structural-intent filing message, retry refusal) renders
    identically on GUI and text legs — both read the same fresh
    record, so the pin drives both legs to the same lines.

## 20.14 Version plan

- **Companies 1.3.14** (both variants, byte-identical except the
  plugin.yml version string, as at baseline): shared stores +
  spine, layer split, unified MarketManager, one close,
  migration tool (an offline `migrate` subcommand of the admin
  console surface, run with the server stopped-to-players per
  §20.8 — implemented as a boot-time one-shot gated on a
  `migration.pending` marker file so it runs before the world
  opens), config family above.
- **NPCs: NO version bump** (call J16) — its reflective seams are
  signature-stable; it consumes §20 unchanged.
- **Factions / Justice / Core / Bridge: no bumps.** Justice and
  NPCs read the new store through the same reflective surfaces.
- Deploy follows the house train: build → test both variants →
  stage → offline migration window (both servers stopped, Tyler
  present for the CEO-collision report if any) → deploy with the
  standing player-count gate irrelevant (servers are stopped by
  design) → boot census verified on both.

## 20.15 JUDGMENT CALLS (decided by recommendation; every one reversible)

- **J1 — "Order book" means §19.2's registry, not a matching
  engine.** §19's locked valuation-priced, company-as-
  counterparty model stands; §20 unifies the book, it does not
  replace the market's shape. *Reversal:* a future section
  designing true bid/ask matching — a new market, not a §20 edit.
- **J2 — Owner follows the HQ** (founding server until the HQ is
  placed; a cross-server HQ move transfers ownership). *Reversal:*
  pin ownership to the founding server forever — a one-field
  rule change; records already carry both stamps.
- **J3 — CEO changes (pushout, control exercise) are
  transactional**, performable from either server; only
  create/dissolve/list/HQ-move are owner-only structural acts.
  *Reversal:* move CEO changes into the structural class — the
  intent queue already exists to carry them.
- **J4 — Name collisions: both companies keep their names**;
  colliding names (only) carry a `[Hybrid]`/`[Vanilla]`
  founding tag on unified surfaces; ambiguous name resolution
  refuses and lists both. *Reversal:* first-registered-keeps-
  the-name + forced rename of the later company — a migration
  re-run option, not a code fork.
- **J5 — Close runner: hybrid primary, vanilla standby** after
  a 15-minute grace, claim-file arbitration, first-server-up
  catch-up if both miss the beat. *Reversal:* swap the primary
  in config (`close-primary-server`) — no code change.
- **J6 — Contract board and bank book stay per-server in v1**;
  only equity escrows cross from the bank's world. *Reversal:*
  follow-on sections unifying either book on this same spine.
- **J7 — Cross-server citizen/faction payouts go through
  per-server payout-intent queues** rather than direct payment
  or a shared purse/treasury fiction. *Reversal:* brief 5
  (unitary factions) deletes the faction half by making the
  treasury directly payable; the citizen half stands until
  NPCs themselves cross, which their SPEC §12 excludes.
- **J8 — Migration membership collisions resolve by seniority**
  (earlier joined-at survives) for board/employees; **CEO
  collisions halt the merge** for a manual call in the offline
  window. *Reversal:* Tyler rules a different tiebreak (or a
  CEO ruling) at the migration report — the report prints
  before anything installs, so the call costs no rework.
- **J9 — Home government is the home FACTION's live government**;
  government-type changes flow through automatically, and an HQ
  move into wilderness does not orphan the company. *Reversal:*
  snapshot the government id at founding — one stored field,
  but every §7/§17/§71 read then needs a snapshot branch.
- **J10 — Founding server is metadata, not a rule axis.** No
  gate, price, or power reads `founding-server` except the
  collision tag. *Reversal:* any future per-server rule names
  itself a new call against this one.
- **J11 — Two-record trades use a write-ahead journal with
  roll-forward recovery**, not lock-both-and-hope. *Reversal:*
  none sensible — removing it reopens the crash window; the
  journal is internal and invisible when nothing crashes.
- **J12 — Shared-dir failure degrades to refusals, never to a
  local fallback book.** *Reversal:* none recommended; a
  fallback book is a forked treasury by another name.
- **J13 — Stale-lock timeout is 30 seconds** (`lock-stale-
  seconds`), steal logged. *Reversal:* config retune; the
  revision check bounds the harm of any value.
- **J14 — The holdings index (counts + HQ server) lives in the
  shared record**; chunk-level physical facts never copy into
  shared state. *Reversal:* move the index to a third shared
  record per company if write contention on the company record
  ever shows up in practice — the index's readers already treat
  it as a separable map.
- **J15 — §18 servicing, payday and upkeep partition by owner /
  physical location** (§20.7) rather than electing one server
  to run all cycles. *Reversal:* a single-cycle-runner election
  reusing the close-claim mechanism, if partitioned cycles ever
  confuse an audit.
- **J16 — No NPCs version bump.** Its seams are signature-
  stable under §20. *Reversal:* if the §71 build's CompanyInfo
  HQ exposure lands first and changes a signature, that train
  carries the bump and §20 rides it.
