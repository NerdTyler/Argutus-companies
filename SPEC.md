# ArgutusCompanies — SPEC (LOCKED 2026-11-27)

Separate Bukkit/Paper plugin (NOT part of ArgutusFactions). Two build variants
like the other house plugins: hybrid (MC 1.21.1 / Youer) + Paper 26.3.
Dependencies: Vault (treasury via DivinityEconomy), ArgutusFactions API
(territory owner + government type lookups), ArgutusCore (job identity for
industries), BlueMap (HQ markers), MC Bridge event feed (theater).
Companies are a parallel layer to factions: a player can belong to a faction
AND a company at once.

## 1.3.4 board-parity + delivery-chest note (2026-11-29)

Built + tested + staged only, not deployed (rides the §65+§66
release train). Three fixes, all on the contracts board (§6/§13A/§16
interface law — GUI + text, full parity):

1. **Hub parity.** The Contracts board button existed only in the
   company-member branch of the /company hub; a player with no
   company — including a faction leader whose own Director posts the
   contracts — had NO GUI path to the board while /company contract
   list showed it in full. Root cause: the board's ENTRY POINT was
   gated to company members; the board itself and the text list read
   the same store and were never broken. The hub layout is now data
   (Menus.hubSlots, consumed by screenHub) and the company-less
   branch carries the same button at the same slot 23, lore: "You do
   not need to belong to a company to work the board." Parity rule
   restored: every public board is reachable from both hub branches.
   Pinned by HubLayoutParityTest (fails on 1.3.3, passes here).
2. **Listings name origin + destination.** A contract may carry an
   origin/destination stamp: the posting town and the designated
   delivery chest ("world;x;y;z", the NPCs TownStore format), set at
   post time through the reflective seam Contract.stampDelivery —
   the Contract constructor is UNCHANGED (NPCs resolves it by exact
   signature). The stamp renders identically on the GUI board, the
   text list, and the detail view (one source: Contract.originLine/
   deliveryLine; the detail view reuses the board lore). Purpose
   rides the description as before. Unstamped contracts (Companies'
   own post flows have no town store) show poster + purpose only and
   name no chest. NPCs-side follow-up, routed separately: the
   Director's postDeliveryContract call sites stamp the town name +
   the town's material/food store string — both already in scope
   there; until it lands, Director contracts list without a chest.
3. **Deposit-only delivery chests.** A hauler with an ACCEPTED
   stamped contract gets deposit-only access to that one chest:
   open (a HIGHEST-priority rescue lifts Factions' HIGH claim
   refusal for exactly that block and that acceptor) and place the
   contract's item — including inside faction-claimed land. Nothing
   withdraws; the access reads live contract state, so it ends on
   completion, cancellation, or expiry. Applies to free agents and
   company haulers under the same acceptor test the deliver command
   runs. Deposits credit the SAME delivered counter and completion
   payout as /company contract deliver — physical chest and command
   are two doors into one verification; the command path is
   unchanged. Drags into the chest are refused (their per-slot split
   cannot be credited exactly); click and shift-click deposits
   remain. **Junk rule, decided:** the chest accepts ONLY the
   contract's item from that hauler — the permission exists to
   fulfil one contract, so it carries exactly that item; junk cannot
   be dumped through it, and every placed unit is a verifiable unit.
   Non-acceptor players are untouched: the town's own people use
   their chest as before. Click classification + capacity math are
   pure (DeliveryChestMath, unit-pinned), following the deposit-only
   precedent ProtectionListener set for company storage (§12).

## 1.3.5 interface-parity note (2026-11-29)

Built + tested + staged only, not deployed (rides the same release
train as 1.3.4). The full interface-parity audit found 17 SMALL
violations in Companies (0 LARGE); V-01 (contracts board entry) was
fixed in 1.3.4 above. 1.3.5 fixes the remaining 16 — same data, same
rules, both legs; the stricter leg wins on gates. Pinned where the
codebase has a seam (ParityFixesTest, ContractDescriptionParityTest,
MarketTradeParseTest; 118 → 132 tests per variant):

1. **Bank counter (GUI leg added).** The bank screen promised
   "Approve / counter / decline" and the text leg had all three, but
   the application item only approved/declined. Right/middle-click now
   counters (rate prompt, then term prompt) through the same
   BankManager.counter; the click-mode decision is data
   (Menus.bankAppClick).
2. **Capital waiver (GUI leg added).** A faction application pledging
   its capital claim (R12) shows a "Waive capital claim" button beside
   its confirm button on the borrower screen, running
   BankManager.recordCapitalWaiver behind a confirm screen.
3. **Deposit guarantee (GUI leg added).** The state-target screen
   offers "Guarantee deposits (R8)" on bank targets to Officer+
   viewers, running BankManager.setGuarantee (which still enforces
   leadership + own-charter itself).
4. **Faction-borrower confirm filter (bug fix).** The borrower
   screen's pending-confirmation filter matched only the player's UUID
   or their company id, so a FACTION application's confirm button
   could never render — though authorizeBorrower signs faction
   applications and the apply wizard offers faction borrowing. The
   filter is now Menus.borrowerAppVisible: player, own company, or
   own faction, mirroring the manager's signer set.
5. **Wage 0.** The GUI wage prompt accepts 0 ("0 disables payday"),
   matching text `wage set 0`. The acceptance rule is shared data
   (Menus.amountAccepted): wage allows zero, every money-moving
   prompt stays positive-only.
6. **Member roster (text leg added).** `/company members` prints the
   Members screen's roster — every member, name + role, same order
   (role, then name) — from the same allMembers() data.
7. **Claims list (text leg added).** `/company claims` prints the
   Claims screen's rows: key, chunk, ★HQ, landlord faction, eviction
   deadlines, from the same three maps.
8. **Browse picker filter unified.** The browse picker removed your
   own company (in two duplicated branches) while text `list`
   includes it. UNIFIED ON INCLUDE for browse — the browse screen is
   the list's twin; state/spy/mole pickers still exclude your own
   company (Menus.pickerIncludesOwn).
9. **Text info field set completed.** `/company info` now prints the
   info screen's seven conditional lines under the same conditions:
   monopoly grant + expiry, Theocracy blessing, vassal status,
   Technocracy certification, expansion freeze, trade suspension,
   parent company.
10. **Credit lookup resolver unified.** The GUI lookup resolves
    player → company → faction exactly like text `bank credit`
    (faction branch added) and prints the same fields (entry count,
    lockout, outstanding debt incl. outstanding-default suffixes).
    The My-credit screen now aggregates all four borrower identities
    the viewer carries: PLAYER, CITIZEN, own COMPANY, own FACTION.
11. **Loan-apply bank picker paged.** The wizard's bank list was
    hard-capped at 18 (slots 9-26) with the footer's page arrows
    ignored. It now pages at 18 per page (Menus.bankPickerSlice).
12. **Tab completion depth 3+.** Contract short-ids for
    accept|deliver|done|confirm|cancel; `bank counter` app-ids;
    player names for board add|remove and pushout call; job ids for
    industry set; company names for tenancy|charter grant|revoke,
    collectivize call, spy intel|siphon|mole, debt buyout;
    seize|dissolve + appointee names for debt buyout; mode
    (self|company|faction) + nominee names at depth 4+ for market
    buy|sell|control|boardclaim. Depth-2 collectivize now offers only
    call|vote (tenancy/charter only grant|revoke).
13. **Help lists disband.** One line: `disband confirm` (CEO), plus
    the new members/claims verbs.
14. **State-target rank display.** The header prints the caller's
    real rank (Menus.factionRankLabel: Leader/Officer+/Member/
    Recruit from the hook's rank level) instead of labelling every
    non-leader "Officer+"; below Officer+ the tenancy/guarantee
    buttons are replaced by a note naming the gate (the managers'
    gates are unchanged and identical on both legs).
15. **Contract description limit unified.** The wizard truncated at
    48 chars, the text post stored unlimited. ONE limit now lives in
    ContractMath (MAX_DESCRIPTION_LENGTH = 48) and is enforced inside
    postContract itself; the wizard no longer truncates locally.
    POLICY CHOICE (Tyler may reverse): the existing 48-char cap won
    over no cap — the wizard's prompt asks for a "Short contract
    description", so the cap reads as designed intent.
16. **Market buy/sell quote-and-confirm on both legs.** The GUI
    quoted (MarketMath.buyQuote/sellQuote) and confirmed before
    executing; text `market buy|sell` executed immediately. POLICY
    CHOICE (Tyler may reverse): confirm on BOTH legs, following the
    house precedent set by the text delist squeeze-out (19.12/F1).
    The text trade now prints the GUI confirm screen's exact quote
    lines and executes only when the identical trade is repeated
    with a trailing `confirm` (grammar pinned by MarketTradeParseTest);
    execution still runs the same MarketManager.buy/sell at the live
    price, exactly as the GUI confirm does.

No overlap with the 1.3.4 delivery-chest/board work: hubSlots, the
contract board screens, and the delivery-chest paths are untouched.

## 1.3.6 re-audit mop-up note (2026-11-29)

Built + tested + staged only, not deployed (rides the same release
train). The interface-parity RE-audit verified all 17 original
Companies violations closed and the 1.3.4/1.3.5 surfaces clean, but
found 2 NEW SMALL violations — the only two GUI handlers in the
codebase that mutate state through a bare field set whose twin text
leg gates at execution while the GUI gated only at render:

1. **Wage (N-01).** The GUI wage handler ran `co.setWage` with no
   role check; the BOARD+ condition existed only where the treasury
   screen renders the button. Text `wage set` refuses at execution
   ("Only the CEO and board set wages."). The handler now consults
   the shared predicate Menus.wageAllowed (role at least BOARD) at
   dispatch and again inside the amount callback, where setWage
   runs, refusing with the text leg's exact sentence.
2. **Dividend policy (N-02).** The GUI mk-dividend handler ran
   `l.setPayoutRatio` with no CEO check; the CEO condition existed
   only where the market screen renders the button. Text
   `market dividend` refuses at execution ("Only the CEO sets the
   dividend policy."). The handler now consults the shared predicate
   Menus.dividendAllowed (role is CEO) at dispatch and again inside
   the prompt callback, before setPayoutRatio, refusing with the
   text leg's exact sentence.

Neither act has a manager method in either leg (both legs set the
field directly), so the predicates live as pure Menus seams and are
pinned by ExecutionGateParityTest (132 → 134 tests per variant).
No other behavior changed; the 1.3.4 delivery-chest/board work and
the 1.3.5 fixes are untouched.

## 1.3.7 pre-deploy fix-wave note (2026-11-29)

Built + tested + staged only, not deployed (rides the same release
train). The pre-deploy parity audit of 1.3.6 (89 surfaces) found 4
NEW SMALL violations; all four are fixed here. The wave's original
builder completed the source work in the vanilla tree but ended
before syncing, staging, or reporting; a finisher cross-checked
every item against the code, synced the hybrid tree (byte-identical
to vanilla except the plugin.yml version string, as at baseline),
ran both suites, and staged.

1. **Disband gate (NEW-1).** The GUI disband handler was the one
   bare-mutation handler the 1.3.6 mop-up missed: the CEO condition
   existed only where the governance screen renders the button, the
   dispatch checked nothing, `confirm-yes` ran the stored Runnable
   unvalidated, and `CompanyManager.disbandCompany` had no actor
   gate — while text `disband` refuses at execution ("Only the CEO
   can disband the company."). The gate now lives in the manager:
   `CompanyManager.disbandByCeo` checks CEO and refuses with the
   text leg's exact sentence; the text leg routes through it too.
   The GUI dispatch checks the mirror predicate
   (Menus.disbandAllowed) at the act, and the confirm callback runs
   the manager gate itself, so a role change between render and
   confirm is honoured. Internal dissolutions (nationalize, debt
   buyout, admin) still call disbandCompany directly, gated by
   their own paths.
2. **Borrower confirm row (NEW-2).** screenBorrower's
   pending-confirmation row ran a bare counter from slot 27 over
   every matching application: with 19+ pending, confirm buttons
   overwrote the fixed Apply/Deposit/My-credit buttons, landed
   under the footer, and wrote outside the 54-slot inventory. The
   row now owns slots 27-44 only and pages on the pure window
   Menus.confirmRowRange (Holder.subPage, arrows at 48/52):
   applications stay whole — a confirm and its capital-waiver
   button never split across pages — and a page past the end
   clamps to the last page. Pinned by BorrowerConfirmRowTest
   against the real layout seam.
3. **Info field sets (NEW-3).** The browse view (screenView)
   showed only CEO / industry / members / claims / tier / HQ
   government, hiding treasury, wage, debt and the conditional
   state lines text `info` prints for the same company; screenInfo
   also omitted the ON STRIKE line. Both GUI info screens now
   render the full text field set from the same reads, with the
   eight conditional state lines (monopoly, blessing, vassal,
   certification, freeze, suspension, parent, strike) drawn from
   one shared builder (Menus.stateLines) under the same
   conditions, in the same order, as the text printer.
4. **Completion truth (NEW-4).** Tab completion hid accepted
   tokens at six positions; all are now offered: `wage` → `set`
   and `disband` → `confirm` at depth 2; `contract post` offers
   the poster type (player|company|faction), the kind
   (delivery|service), and open|closed at exactly the positions
   the parser reads them; `spy mole` offers the `end` token
   beside company names; `bank credit` offers all three target
   kinds the resolver accepts (online players, companies,
   factions — via the new FactionsHook.factionNames read); and
   the `admin` family is offered only to senders holding
   argutuscompanies.admin, at depth 1 and in the bank/market
   depth-2 lists, matching what the handlers would accept.

134 → 142 tests per variant (ExecutionGateParityTest gains the
disband pin; BorrowerConfirmRowTest is new). No other behavior
changed; the 1.3.4/1.3.5 surfaces and the 1.3.6 wage/dividend
gates are untouched.

## 1.3.8 full-audit fix-wave note (2026-11-29)

Built + tested + staged only, not deployed (rides the same release
train). Tyler's ruling B on the FULL parity audit of the final
1.3.7 tree (95 surfaces, 81 clean): fix all 11 SMALL violations.
All 11 are fixed here; no gate, price, or rule changed anywhere —
every fix aligns a render, a readout, a list, or a completion with
the leg that was already correct.

1. **Own-info employees count (V-01).** screenInfo's Members line
   was the only one of the three info legs missing the employees
   figure; it now prints "(board B, employees E)" like text info
   and the browse view.
2. **Member-screen Fire render (V-02).** The Fire button rendered
   for any BOARD+ viewer against any non-CEO target, including
   board targets the manager refuses ("Only the CEO can fire a
   board member."). The render now follows the pure predicate
   Menus.fireOffered, which mirrors the manager's rule exactly;
   the manager gate itself is unchanged.
3. **Monopoly completion (V-03).** `monopoly` gains its depth-2
   token (grant) and its depth-3 company names, like the
   tenancy/charter siblings it was missing beside.
4. **Contract expiry on text (V-04).** The text board line now
   prints "expires in Nh" — the datum the GUI's contractLore has
   always carried and the text leg had nowhere.
5. **Borrower loans truncation (V-05).** screenBorrower's loans
   rendered via pageSlice (45) from slot 0, and the NEW-2
   confirmation row then overwrote slots 27-44: loans 28-45 of
   page 1 appeared on no page. The loans now page at 27
   (Menus.BORROWER_LOAN_PAGE) on the shared pure window
   Menus.windowRange, clamped to the last page; the row's own
   subPage pager is untouched.
6. **Borrower pending set on text (V-06).** New verb `bank
   pending`: the GUI borrower screen's confirmation set as a text
   list — the signer set is the GUI's own predicate
   (Menus.borrowerAppVisible, now public so both legs share it:
   the player, their company, their faction) over the row's
   states (AWAITING_CONFIRM, COUNTERED), with the capital-waiver
   prerequisite named inline where Menus.capitalWaiverOffered
   holds. `bank applications` remains the bank-side queue.
   Completion for confirmapp/waivecapital is scoped to the same
   signer set for player senders (console keeps the full set);
   approve/decline/counter keep the bank-side full set.
7. **Bank-apply borrower flags documented (V-07).** The
   --company/--faction/--citizen flags the parser scans for were
   in no usage, help, or completion. Both apply usage strings and
   the help's bank line now name them, and completion offers the
   three flags at every apply depth (the parser scans the whole
   argument list, so every depth is truthful). Defaults unchanged:
   personal on both legs.
8. **Market page field set (V-08).** The GUI market company page
   gains text market info's two missing fields: window-avg
   treasury (folded into the Treasury line) and the Majority
   holder line, from the same reads the text printer uses.
9. **Portfolio truncation (V-09).** screenMarketPortfolio dropped
   every holding past the 36th while its total line still summed
   them. Holdings now page at 36 (Menus.PORTFOLIO_PAGE) on
   Menus.windowRange; the total still sums every holding, and the
   footer arrows reach them all, like text portfolio.
10. **Admin completion depth (V-10).** The three admin families
    stopped completing at the family word. Now, for
    argutuscompanies.admin holders only: `/company admin` offers
    its verbs at depth 2 and its targets at depth 3 (found →
    players; disband/setceo → companies), with setceo's player at
    depth 4+; `bank admin` offers freeze/thaw/setnpc company
    names, courtorder/forcestate loan ids, execute's loan id and
    new-CEO player, foundingloan's company and faction, and
    ceiling's faction; `market admin` offers npctrader's company
    and on|off, and ceiling's faction.
11. **Bank sellloan / execute depth-4 targets (V-11).**
    sellloan's buyer-bank name completes at every depth ≥4 (the
    name is the remainder before the price — the same convention
    debt buyout uses for its appointee), and execute's new-CEO
    player completes at depth 4.

NAMED CHOICES: (a) the V-06 list is a NEW verb, `bank pending`,
rather than a mode of `bank applications` — the two sets are
different audiences (borrower vs bank) and the standing usage
lines keep them distinct; (b) V-03/V-10/V-11 completion offers
multi-token names at every depth the parser reads a remainder,
matching the debt-buyout precedent, instead of trying to detect
where a name ends; (c) V-05/V-09 page on one shared pure window
(Menus.windowRange) rather than two bespoke slices, clamped to
the last page like confirmRowRange.

142 → 146 tests per variant (FullAuditFixesTest is new: the
window ranges for both bounded regions and the fireOffered
matrix). The hybrid tree is byte-identical to vanilla except the
plugin.yml version string, as at baseline. No other behavior
changed; the 1.3.4-1.3.7 surfaces and gates are untouched.

## 1.3.9 tail-fix note (2026-11-29)

Built + tested + staged only, not deployed (rides the same release
train). Tyler's ruling A on RE-AUDIT 2 of the 1.3.8 tree: fix the
tail first, then ship. The audit's one NEW finding for Companies
was N-1 — two bank-admin enumerable-token positions still
completed wrongly inside the family V-10 had opened. Both are
fixed here; completion-only, permission gate
(argutuscompanies.admin) unchanged, no execution path touched.

1. **setnpc on|off position (N-1).** The completer offered
   company names at every depth ≥4, but the parser reads the
   company as the remainder up to the LAST token and that last
   token as the on|off flag — so at the flag position completion
   over-offered companies and never offered on|off. setnpc now
   discriminates by length exactly as market admin's npctrader
   case already did: company names at args.length == 4, on|off
   beyond.
2. **forcestate state position (N-1).** The state token (the
   parser reads Loan.State.valueOf on the token after the loan
   id) offered nothing. It now offers every Loan.State name at
   args.length == 5; the loan-id position at args.length == 4 is
   unchanged.

The decision is one pure helper,
CompanyCommand.bankAdminFixedTokens(sub, argCount), returning the
fixed tokens for a position or null where the position is
data-driven; the completer consults it for both cases, so the
market and bank admin on|off shapes now share one stated rule.

146 → 152 tests per variant (BankAdminCompletionTest is new: six
pins over both positions). The hybrid tree is byte-identical to
vanilla except the plugin.yml version string, as at baseline. No
other behavior changed; the 1.3.4-1.3.8 surfaces and gates are
untouched.

## 1.3.10 GUI-flow fix note (2026-11-29)

Built + tested + staged only, NOT deployed — holds for Tyler's
ship word. Tyler's ruling (B) on the 2026-11-29 GUI-flow audit:
fix all 14 Companies findings (4 LARGE + 10 SMALL).

**L1 — chat capture is now a pattern, not a trap (Prompts).**
Every chat prompt in the plugin arms with a visible notice (the
question, that typing "cancel" returns to the menu, and a
120-second expiry), a working cancel that REOPENS the panel the
prompt came from, expiry that stands the prompt down and reopens
the panel, and a quit handler so nothing armed survives relog.
Resolution is one pure table (Prompts.outcome): EXPIRED beats the
text, "cancel" beats acceptance. Every money prompt in Menus now
routes through askReturn / promptAmount with an explicit return
panel, and a non-numeric amount reopens the panel it came from
instead of stranding the player in chat.

**L2 — member actions act on the record (NAMED CHOICE).**
Fire / Appoint (boardAdd) / Remove-from-board (boardRemove) /
pushout successor (pushoutCall) no longer require the member to
be online: CompanyManager carries UUID overloads that act on the
member's record, the GUI dispatch resolves the clicked member's
UUID (never an online lookup), and the member screen states
"Offline — appoint / remove / fire act on their record now".
The Player overloads the text leg calls are unchanged.

**L3 — state door in the no-company hub.** hubSlots' guest branch
carries open:picker-state at slot 31, the same slot as the member
branch — state actions resolve the actor's faction, never their
company, so a company-less faction leader reaches tenancy,
charters, nationalization and guarantees from the hub.

**L4 — borrower footer collision closed.** The borrower screen's
chrome is one slot table (Menus.borrowerSlots): Apply 45, deposit
46, credit 47, confirm pager 48/52, Back 49, loan pager 50/53.
The shared footer's Previous arrow no longer renders on this
screen at all, so it can never overwrite Apply again; the loan
pager's Previous shows only past page 0 and its Next only when a
next page exists.

**S1 — no blank pages, no phantom Next.** The shared footer
renders Next only when a next page exists (Menus.hasNextPage
over the list totals pageSlice and the windowed screens now
record); pageSlice and bankPickerSlice clamp out-of-range pages
to the last page. The V-12 pin that asserted an empty sublist for
an out-of-range bank-picker page was updated to the clamped
semantics — that empty page was the S1 bug.

**S2 — Back remembers where you came from.** Holders carry a
parent; the bank-loan screen's Back returns to the screen that
opened it (borrower page or Loan book), and the borrower screen's
Back returns to its opener (bank screen or hub).

**S3 — contract detail gates on the poster.** Confirm completion
and Cancel render only for the contract's poster (the new
CompanyManager.isContractPoster, the same test execution
enforces); Cancel also renders only while OPEN or ACCEPTED — it
previously rendered for every viewer in every state.

**S4 — no blank screens.** Governance explains itself when
nothing is live for the viewer; Espionage explains the board's
watching role (previously a bare back-bar for BOARD); an empty
deposit ledger says so.

**S5 — Back keeps the list page.** Back navigation returns the
parent holder itself (page, filters and ids intact) wherever a
parent exists, instead of minting a fresh page-0 holder.

**S6 — player-picker Back returns to its flow.** The picker's
Back follows the parent holder, so the buyout-appointee pick
returns to the buyout flow, not the hub.

**S7 — market power acts use picker + confirm.** Exercise-control
and claim-board-seat pick their nominee in the heads picker
(purpose mk-control:<mode> / mk-board:<mode>) and confirm on the
shared confirm screen — no more name-typed-in-chat with no
confirmation. The manager calls are unchanged.

**S8 — renders match the gates.** Industry items offer the set
action only to the CEO (lore states the gate for everyone else);
Set deposit rate renders only for bank officers (CEO/board).
NAMED CHOICE: the credit lookup and the citizen-microloan toggle
stay offered to every bank member — both legs let every member
run them today (no role gate in the manager or the text leg), so
hiding them in the GUI alone would break leg parity instead of
fixing a refusal.

**S9 — the wizard tells the truth.** The POST button renders
ready (emerald) or not-ready (grey, listing what is missing via
Menus.postMissing); the "Paying as" cycle lands only on poster
types the player actually has (COMPANY needs a company, FACTION
needs a faction — Menus.nextPosterType skips the rest).

**S10 — contract acts land on the detail.** Accept, Mark-done
and Confirm now reopen the contract detail like Deliver always
did; Cancel still lands on the board (the contract is gone).

152 → 171 tests per variant (GuiFlowFixesTest is new: 19 pins
over the four LARGE seams and the S1/S3/S7/S8/S9 pure seams; one
V-12 pin updated per S1 above). The hybrid tree is byte-identical
to vanilla except the plugin.yml version string, as at baseline.

## 1.3.11 GUI-flow tail fix note (2026-11-29)

Built + tested + staged only, NOT deployed — ships with the flow
train on Tyler's ruling (A): fix the re-audit tail, then ship.
The 1.3.10 re-audit left Companies at 13/14 closed with S2
PARTIAL and two NEW SMALLs, both in seams the fix wave itself
introduced. All three are closed here.

**S2 completed — the loan detail's exits are parent-aware.**
bk-prepay's prompt and bk-cure's confirm hardcoded a fresh
borrower page as their return, so a bank officer who opened the
loan from the Loan book landed on their personal borrower page
after acting. Both now return through Menus.loanReturn: the
exact parent holder the screen's own Back uses (Loan book or
borrower page, page intact), with the borrower page kept only
for cold opens. bk-execute — the loan detail's third exit with
the same hardcoded return — follows them (same-screen
extension, named here). To carry bk-cure, the shared confirm
screen now stores the exact back holder alongside the back
screen name and reopens it on Confirm/Cancel; call sites that
pass a fresh holder see no change, because that object is the
fresh copy.

**NEW-1 — no dead Next arrow (NAMED CHOICE: suppress, don't
paginate).** The footer's unnoted-screen fallback rendered a
permanent no-op "Next page →" on the two non-list screens that
use it — the loan detail and the market company page. Rather
than invent pagination for screens with nothing to page, both
now note an EMPTY list (the bank screen's existing precedent),
so the arrow never renders; Back keeps its footer slot. The
footer's decision is one pure seam (Menus.nextArrowShown):
unnoted screens keep the historical always-render, a noted
empty list draws nothing, a noted list draws exactly when a
next page exists.

**NEW-2 — prompt returns keep the list page.** The parent
mechanism covered clicks but not prompts: prompt callbacks
reopened fresh holders and reset the page. The bank-apps
counter chain (both chained prompts and the final reopen) and
the bank-apply wizard's field prompts (amount, days, rate,
equity percent, collateral reference, purpose), its bank pick
and its borrower cycle now thread the LIVE holder through, so
an officer countering from page 2 of the applications queue —
or paging the wizard's bank picker — stays on that page. The
bank-apps approve/decline confirms and the borrower screen's
own exits (bk-deposit-pick, bk-confirmapp, bk-waive) take the
same threading (same-pattern extension, named here); the
wizard's Submit still ends on the borrower page by design —
the application is filed and the wizard discarded.

171 → 174 tests per variant (three new pins in
GuiFlowFixesTest: the nextArrowShown truth table, loanReturn's
parent identity, and its cold-open borrower fallback). The
hybrid tree is byte-identical to vanilla except the plugin.yml
version string, as at baseline. No other behavior changed.

## 1.3.12 shipped-code audit fix note (2026-11-29)

Built + tested + staged only, NOT deployed — ships on Tyler's
word after the re-audit of the fixed code. The full audit of the
shipped flow train (parity + flow lenses, fresh readers) left
Companies with two NEW findings; both are closed here.

**NEW-1 (LARGE) — the text leg manages member records, like
the GUI.** The 1.3.10 L2 fix gave the GUI record-based member
management (CompanyManager's UUID overloads), but the text
handlers still resolved their targets through
Bukkit.getPlayerExact, so /company fire, /company board
add|remove and /company pushout call all failed on an offline
member with "Player X is not online." The three handlers now
resolve the typed name against the company's own member
RECORDS — the pure seam logic/MemberRecords, an exact
case-insensitive match under the byName convention — and call
the same UUID overloads the GUI calls, so the manager's role
and scope gates judge the resolved record exactly as they
judge a menu click (a non-employee named for the board still
hears "must be an employee of the company first", a non-board
name still hears "not on the board"). Two records carrying
one display name resolve to a refusal that names the GUI,
never a silent pick. Tab completion mirrors the reach: fire
and board offer the company's own record names (offline
included), pushout call offers the board's record names (the
GUI candidates screen's set); invite stays online-only on
both legs, as an invite needs its target present. NAMED
COURTESY in the rewritten fire handler: a missing player
argument now prints its usage line, where the old handler
silently did nothing (the board handler's existing pattern).

**NEW-2 (SMALL) — bk-sell's exits honour the parent holder.**
bk-sell was the loan detail's one exit the 1.3.11 tail fix
did not move: its prompt reopened a rebuilt loan holder and
completion opened a FRESH bank-book holder, so an officer who
opened the loan from the book's page N landed on page 1, and
a borrower-page user landed on the book at all. The sale now
routes every exit — prompt cancel, format error, completion —
through Menus.loanReturn like bk-prepay / bk-cure /
bk-execute: the loan screen's exact parent (Loan book or
borrower page, page intact), the borrower page only on a
cold open. The sale itself (bank().sellLoan, its format /
buyer / price errors) is untouched.

174 → 182 tests per variant (eight new pins in
logic/MemberRecordsTest: exact and case-insensitive
resolution, trim, not-found, blank/null, the ambiguous-name
refusal, and the completion-name set). The hybrid tree is
byte-identical to vanilla except the plugin.yml version
string, as at baseline. No other behavior changed.

## 1.3.13 code-quality note (2026-11-29)

Built + tested + staged only, not deployed. Behaviour-preserving
pass (Tyler: "optimize the code and make it legible for agents
and humans") — no design number, rule, surface, config key, or
persisted key changed. 182 → 182 tests per variant (no test
added or removed; GuiFlowFixesTest's type references renamed
with the class below).

Optimized, each measured before touching it (primitives priced
on this VM against the real libraries; call-count reductions
counted in the code):

1. **Upkeep landlord resolution (CompanyManager.runUpkeep).**
   factions.byId is a reflective call into ArgutusFactions that
   builds a FactionInfo per call (~180–200 ns for the bare invoke
   vs ~20 ns for a map get, before the FactionInfo construction).
   It ran once per CLAIM plus once more per landlord for tribute.
   Now each distinct landlord's government is resolved once per
   company per run into a local map (nulls cached via
   containsKey); the tribute loop reads the same map. Reflective
   calls per company: (claims + distinct landlords) → (distinct
   landlords).
2. **Market close listing scan (MarketManager.runClose).** The
   four close steps each called listedCompanies() afresh — a full
   scan of every company plus a name sort per step. At 500
   companies the scan+sort costs ~0.6–1.5 ms, so a close paid it
   four times. The listed set is now computed once and shared by
   all four steps; no step changes a company's listed status, so
   each step iterates the identical list it would have rebuilt.
3. **Config snapshots (BankManager, Menus market screens).**
   cfg() rebuilds a ~21-field record from YamlConfiguration on
   every call — measured ~44 µs per rebuild. The bank daily cycle
   rebuilt it per serviced loan (plus per default); it now
   snapshots once in runDailyService and threads the record
   through serviceLoan/declareDefault. The portfolio screen
   rebuilt the market cfg twice per rendered holding and the
   company market page per use; each render now snapshots once.
   Config cannot change mid-pass or mid-render (single main
   thread), so a snapshot is the value every rebuild would have
   produced. Single cfg() calls on click/command paths are
   unchanged — one rebuild per user action is not waste.

Legibility:

4. **gui.Holder renamed to gui.MenuHolder.** The bare name
   collided with MarketMath.Holder (a share holder — a different
   concept), and the two met constantly in Menus (a
   marketHolder(MenuHolder) returns a MarketMath.Holder). The
   qualified name follows ArgutusCore's <Feature>Holder
   convention (JobsHolder, SkillsHolder). Runtime GUI state
   only, never persisted — no saved data touched. GuiFlowFixesTest
   references renamed to match (the only test change).
5. **ARCHITECTURE.md added at repo root:** entry points, the
   manager map, pure-logic inventory, where state lives, the
   reflective seams (inbound and outbound), and the SPEC
   section → code map, completing §-traceability.

Removed, each with grep proof (declaration was the ONLY
occurrence in the whole workspace — no production caller, no
test caller, no reflective/string consumer):

6. **CreditEntry.borrowerKey()** — a "type|id" string nothing
   ever built or read.
7. **Company.setName(String)** — no company-rename feature
   exists anywhere; the name is set at construction only.
8. **Prompts.disarm(Player)** — the quit handler inlines the
   same map removal; no caller ever used the convenience.

Deliberately left alone:

- **MarketManager's citizen API (§19.15)** — citizenSell,
  isListed, indicativePrice have no caller TODAY, but they are
  the designed reflective surface the locked spec draws
  ("citizen buy/sell … through the SAME core trade path");
  NPCs' MarketHook already resolves four sibling methods by
  name. Deleting spec'd seam surface as "dead code" would break
  the seam's designed half. Kept, and ARCHITECTURE.md says why.
- **Test-only pure seams** (BankMath.bridgeLoanAllowed,
  MarketMath.proRataDraw, MarketListing.reclaimOrphanShares) —
  the codebase's established pattern: pure rules pinned by tests
  ahead of/alongside their wiring. Removing them would cut the
  test count and the pins with it.
- **Bukkit event handlers** (onEnable/onClick/onChat/…) — a
  naive caller scan flags them; they are invoked by the server
  via registration, not by code.
- **The Director-cycle listedCompanies() call in
  MarketManager** — per-faction and conditional (only when a
  Director ceiling exists); not one of the close's four steps.
- **Menus' remaining single cfg() calls** — one rebuild per
  render or click, not per row; measured cost is one ~44 µs
  snapshot per user action, and hoisting them further would
  tangle the dispatch code for nothing.
- **Menus itself (3,200 lines)** — large but single-responsibility
  (every screen + click dispatch for one GUI); splitting it would
  be churn against the house pattern, not clarity.

## 1.3.14 §71 company-donations seams note (2026-11-30)

Built + tested + staged only, not deployed. Companies' half of
§71 (company donations; design brief:
`argutus-npcs/COMPANY-DONATIONS-DESIGN.md`, ownership split
§71.6). NPCs owns the policy table, the donor ledger, the coin
verb, the assessment beat and every roll surface; Companies owns
exactly the four seams below plus the booking call. All gates
are pure (`logic/DonationMath`, unit-pinned); 182 → 195 tests
per variant (DonationMathTest, DonationSeamsTest).

1. **Loan write-off act** — `BankManager.forgiveLoan(Player,
   Loan) : String` (null = success, house style). Creditor
   company's CEO only; FACTION-borrower loans only; gift value =
   `DonationMath.writeOffValue(totalOwedLocked, paidTotal)` =
   owed − paid at the moment of forgiveness. The loan closes
   (collateral released, an open default settles), the borrower's
   permanent credit record gains a `CreditEntry.Kind.WRITE_OFF`
   entry (new kind), and the gift books via seam 5. Surfaces
   (§67 parity): text `/company bank forgive <loanId>` + the
   loan panel's Forgive action (render gate
   `DonationMath.writeOffSurface`: FACTION borrower, COMPANY
   creditor, loan open; CEO enforced again in the manager).
2. **Contract gift-flag at acceptance** —
   `CompanyManager.acceptContract(Player, Contract, boolean
   asGift) : String`; the one-arg accept delegates with `false`.
   The pure gate `DonationMath.giftDeclarationAllowed(posterType,
   companyAcceptor, actorIsCeo)`: faction-posted contracts only,
   performing company only, its CEO only, declared at acceptance
   and irrevocable (no unset path exists). The flag persists on
   the contract record (`Contract.giftDeclared`, contracts.yml
   key `gift-declared`) and prints as GIFT-DECLARED on both legs.
   On completion the escrow refunds in full to the poster's
   treasury, the company is paid nothing (no premium, no tax),
   and the waived payout (= the escrowed reward) books via
   seam 5 with form `WAIVER`. Surfaces: text
   `/company contract accept <id> gift` + the contract detail's
   Accept-as-GIFT action (faction-posted only, confirm-first).
3. **State-levy seam** — `CompanyManager.stateLevy(UUID
   companyId, String governmentId, double amount) : boolean`.
   Withdraws from the company treasury and returns true, or moves
   nothing and returns false. Gated by
   `DonationMath.levyAllowed`: the government id (the NPCs policy
   row, passed as the warrant — Companies does not decide
   governments) must be `collective` (surplus sweep) or
   `technocracy` (auto-debit assessment), case-insensitive, and
   0 < amount ≤ treasury. EVERY other government is refused —
   Fascist/Junta assessments are issued by NPCs, never taken —
   so the seam is not a general debit backdoor. The withdrawn
   coin is the caller's to land (pool / faction treasury).
4. **HQ claim key exposure** — `Company.hqClaimKey() : String`
   (mirrors `hqKey()`, the name NPCs' hook resolves) and
   `CompanyManager.companyHqClaimKey(UUID companyId) : String`;
   both return the HQ claim key ("world:x:z") or null (no HQ ⇒
   homeless for §71). NPCs' `CompaniesHook.CompanyInfo` gains the
   `hqClaimKey` field from these reads and resolves claim → town
   through Factions.
5. **Booking call (Companies → NPCs)** —
   `CompanyManager.bookCompanyGift(UUID factionId, UUID
   companyId, double amount, String form) : boolean`, delegating
   to `NpcsHook.recordCompanyGift(UUID, UUID, double, String)`,
   which resolves `NpcManager.recordCompanyGift(factionId,
   companyId, amount, form)` reflectively and SEPARATELY from
   the citizen-purse chain (a pre-§71 NPCs jar never hard-fails
   the purse rail). Forms: `DonationMath.FORM_WRITE_OFF` /
   `FORM_WAIVER` / `FORM_COIN`. Fail-soft per §71.6: NPCs
   unavailable ⇒ the Companies act still completes (the debt
   still dies, the escrow still refunds), no honour books, and
   the act's result line says so. One shared NpcsHook instance
   now serves the market citizen rail and this seam.

No locked number moved; no existing surface changed except the
additive contract `gift-declared` persisted key and the new
WRITE_OFF credit kind.

**Wave 1 audit-fix addendum (2026-11-30, still 1.3.14, staged
only, not deployed).** Three SMALL display/flow fixes from the
fresh audit of the seams above; no money behaviour changed.
SMALL-1: the text `/company bank forgive <loanId>` leg now
matches the GUI's confirm-first flow via repeat-to-confirm —
the first run quotes the exact write-off value
(`DonationMath.writeOffValue`, owed − paid) and the borrower
and arms a confirm (pure `logic/RepeatConfirm`: one arm per
player, keyed by the loan's full id so it cannot leak across
loans, 30-second expiry); only a repeat of the same command
inside the window calls the same `BankManager.forgiveLoan`.
SMALL-2: the text contracts board now prints `GIFT-DECLARED`
(`DonationMath.GIFT_DECLARED_MARKER`) for gift-declared
contracts, matching the GUI lore — item 2's "prints as
GIFT-DECLARED on both legs" claim is now true on both legs.
SMALL-3: `CompanyManager.applyDelivery` no longer announces
"Delivery complete - contract paid out." after a gift-declared
completion (nothing was paid out; `completeContract`'s waiver
announce is the whole story), gated by the pure
`DonationMath.deliveryPaidOutApplies(giftDeclared)` check on
the contract's flag; non-gift deliveries keep the exact line.
Tests 195 → 203 per variant (new `RepeatConfirmTest`, 6 pins;
`DonationMathTest` +2).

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
- **Cross-server (1.3.19, §22):** the board is ONE board across both
  Argutus servers - contracts live as shards in the §20 shared book,
  either server's players post/accept/deliver against the same
  records, and delivery stays physical (the designated chest exists
  on the origin server, which the record names).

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

## 1.3.15 delivery-item guard hotfix (2026-11-30)

Built + tested + staged only, not deployed. LIVE DEFECT: a
Director-materials contract was posted with item id `WOOL`, which
is not a real Bukkit material in MC 26.3 (only the concrete
colours — WHITE_WOOL etc.), making the contract undeliverable;
the hauler discovered it only at delivery time. Guard rail so no
poster can ever create such a contract again:

1. **One rule, one wording** — `Contract.deliverableItem(String)`
   (resolves via `Material.matchMaterial`; null/blank never
   deliver) and `Contract.unknownItemMessage(String)` (names the
   offending id). Only DELIVERY contracts are guarded; SERVICE
   contracts carry no item and are untouched.
2. **Chokepoint: the Contract constructor.** Every creation path
   funnels through it, so it throws `IllegalArgumentException`
   (message naming the item) for an unresolvable DELIVERY item:
   - `CompanyManager.postContract` (the player command + GUI
     wizard) PRE-checks with the same predicate before any escrow
     moves: the poster gets the refusal as the normal error
     string, a warning naming the item is logged, and no record
     is created.
   - The NPCs Director/shortfall hook does NOT use postContract —
     its `CompaniesHook.postDeliveryContract` constructs Contract
     reflectively and inserts it into the manager's contract map.
     The constructor throw makes that `newInstance` fail: the
     hook logs the failure and returns null, and every NPCs call
     site already refunds its escrow on null. No record created.
   - The store load path catches `IllegalArgumentException` per
     record, so a pre-existing bad record is skipped at load with
     a log line naming the item — the rest of the board loads.
3. **Pre-existing bad records on accept/deliver.** Accept never
   resolved the material (a bad contract could be silently
   accepted, trapping the acceptor): `acceptContract` now refuses
   an unresolvable DELIVERY item, naming it. Deliver already
   failed cleanly (no throw) but with a message that named
   nothing: it now names the item via the shared wording. The
   delivery-chest listener already handled a null material
   without throwing and its messages already name the item — no
   change there.
4. **No shipped behaviour moved:** every existing flow posts
   concrete ids (command/GUI uppercase the typed name; NPCs posts
   BREAD and template material keys). Pinned by
   `ContractItemGuardTest` (7 tests): WOOL/unknown/null refused
   naming the item, WHITE_WOOL + BREAD/OAK_LOG/STONE succeed,
   SERVICE untouched, and the reflective hook constructor refuses
   WOOL / accepts WHITE_WOOL. 203 → 210 tests per variant.

## 20. Cross-server companies + the unified stock exchange (Wave 2 item 1, built 2026-11-30)

**Header note (version supersession):** the design brief for this
section (CROSS-SERVER-DESIGN.md) planned the build as Companies
1.3.14, written when the live tree was 1.3.13. Wave 1 (§§68–72 +
the vampire-church law) shipped as 1.3.14 and the delivery-item
guard hotfix as 1.3.15 in the meantime, so §20 builds as
**Companies 1.3.16 / 1.3.16-hybrid1** on the live 1.3.15 tree
(suites 210/210 per variant at the base). Everything else in the
brief stands as written; the brief's J1–J16 are confirmed
implemented below, each marked.

**Tyler's order, main chat, 2026-11-30:** "Finish it all" — Wave 2,
brief 1 of 5. The company ENTITY layer (identity, treasury,
membership, shares, the exchange) becomes ONE system across the
hybrid (1.21.1) and vanilla (Paper 26.3) servers; the PHYSICAL
layer (HQ anchor, claims, chests, industry sites) stays per-server.

### 20.1 The spine — "Shard-and-Refresh"

Shared state lives as ONE FILE PER RECORD (named by immutable
record UUID, never by name) in a shared directory both servers
bind-mount — the house wallet/skills/races pattern, formalised:

1. **Load-fresh-on-read:** no long-lived in-memory copy of a shared
   record; any read that judges money, membership, or standing
   loads the record fresh from disk.
2. **Atomic write:** temp file in the same directory + atomic
   rename; readers never see a torn record.
3. **Revision-checked mutation:** each record carries `revision`
   (monotonic) + `writer` stamp. A mutation is read-fresh → modify
   → write only if the on-disk revision still equals the revision
   read, under a per-record lock (lock directory, stale-lock steal
   after `cross-server.lock-stale-seconds`, default 30, steal
   logged). Revision mismatch = abort, reload, retry once, then
   fail the action honestly (never force-write).
4. **Single logical owner per record:** the record names its owner
   server; only the owner performs structural writes (§20.4).
5. **Money:** a shared record's treasury figure is only ever
   changed under rule 3; there is no second cached balance.

Implementation: `store/SharedRecordStore` (filesystem discipline,
Bukkit-free), `logic/RecordCodec` (CompanyRecord / ListingRecord
flat-map codecs; a record missing revision/writer is REJECTED,
never defaulted), `logic/CrossServerMath` (the spine's pure
arithmetic). Failure modes are §20.10's table, implemented as
written there: stale lock steal, claim races resolved by lock +
revision, clock skew irrelevant to correctness, corrupt records
quarantined (`<uuid>.yml.corrupt-<stamp>`, logged SEVERE, read as
ABSENT — money is never invented from a torn read), and the honest
limit: two players on two servers transacting on the SAME record
in the same second serialize, or one retries and may be refused
("The record changed under you — try again."); they never both
silently win.

### 20.2 What crosses, what stays

Crosses (shared record): identity (UUID, name, industry, founding
stamp, home government §20.5), treasury/debt/wage/bank flags,
CEO/board/employees + pushout/strike/rejoin state, parent/owner
links, governance state (tenancy grants, charters, monopoly,
blessing, vassalage, certification, freeze/suspension flags), and
the whole §19 equity registry. Stays local (per-server
`companies-local.yml`): claim chunk lists, claim landlords,
eviction deadlines, HQ/home location, storage contents, industry
sites. The shared record carries only a holdings INDEX (per-server
claim counts + which server holds the HQ, §20.3.1).

Scope lines (J6, confirmed; amended 1.3.19): the bank book (§18)
stays per-server; the contract board (§6) stayed per-server in v1
and moved into the shared book in 1.3.19 (§22, Tyler's order
2026-12-07) — contracts are shards under the same spine, and the
v1 sentence below now describes only the bank book. The §19.8
equity escrows live in the shared listing record — a loan on
either server pledges against the one registry, and the loan's
own server performs escrow draw/restore/execute as transactional
writes. A contract's payout still moves the one shared treasury
under rule 3 from whichever server completes it.

### 20.3 Data model — the shared directory

```
<cross-server.shared-dir>/
  companies/<company-uuid>.yml      CompanyRecord (entity)
  listings/<company-uuid>.yml       ListingRecord (§19.2 registry)
  contracts/<contract-uuid>.yml     ContractRecord (§22, 1.3.19)
  journal/<tx-uuid>.yml             two-record trade journal (§20.6.3)
  payouts/<server-id>/<intent-uuid>.yml   payout intents (§20.6.4)
  structural/<intent-uuid>.yml      structural intents (§20.4)
  close/<yyyy-mm-dd>.yml            market-close claim + DONE stamp (§20.7)
  locks/                            per-record lock directories (transient)
```

CompanyRecord = every `model/Company` field EXCEPT the physical
slice, plus `revision`, `writer`, `owner-server`,
`founding-server`, `home-faction`, and the `holdings-index` map
(server-id → {claims, hq}). ListingRecord = `model/MarketListing`
whole (holdings, escrows + escrowSources, rings, price history,
control book, intraday accumulators, tradedToday), plus
`revision`/`writer`, the `citizen-home` map (§20.6.4) and the
`last-close-date` stamp (§20.7). An unlisted company has NO
listing record; listing creates it (structural, owner only).
Not shared records: player wallets (DivinityEconomy, unchanged),
citizen purses (NPCs, per-server), faction treasuries (Factions,
per-server until Wave 2 brief 5), BlueMap markers, bridge events.

### 20.4 Ownership and write classes

**Owner = the HQ's server** (J2, confirmed). At founding, before
any HQ exists, the founding server is owner; placing the HQ makes
its server the owner; moving the HQ across servers transfers
ownership (the move is a structural write executed by the old
owner before the anchor lands).

- **Structural (owner only):** found, disband/dissolve (any path),
  list/delist (incl. squeeze-out), HQ move, ownership transfer,
  collectivize/nationalize execution. A structural act INITIATED
  on the non-owner server is not refused: it is written as a
  structural intent (`structural/<uuid>.yml`) and the owner drains
  intents on its minute tick, executing through the same manager
  paths; the initiating player is told plainly: "Filed — executes
  on ‹owner server› within a minute." (`CompanyManager.
  structuralGate` / `drainStructuralIntents`; the queue is visible
  via `/company admin structural`.)
- **Transactional (either server, rule 3):** hire/fire/board
  add-remove (record-based, §1.3.12), pushout call/vote/tally,
  strike acts, wage/dividend-policy sets, treasury
  deposits/withdrawals, payday/upkeep charges, all §19 trades,
  escrow draw/restore/execute, §71/§72 acts, tenancy/charter/status
  grants by a faction acting on its own server.
- **Local physical (the server the land is on):** claim/unclaim,
  HQ anchor placement, storage, eviction countdowns; the acting
  server then updates the holdings index transactionally.
- **CEO change is transactional, not structural** (J3,
  confirmed): pushout completion (§4) and control exercise
  (§19.8) install a CEO through the same manager path from either
  server.

The one-company-per-player rule (§1) is judged against the SHARED
records (`CompanyManager.sharedCompanyOf`): a player in a company
on vanilla is in that company on hybrid — same record, same role.

### 20.5 Home government — the home faction's LIVE government (J9, confirmed)

At founding the record stores `home-faction` = the faction owning
the territory the founder stands in (null if wilderness). The
stored fact is the FACTION, not a government snapshot: if that
faction's government TYPE later changes, the company's home
government is the faction's CURRENT type, read fresh through the
Factions hook (`CompanyManager.homeGovernmentOf`); §7's climate,
§17's table and §71's rows already read faction → government
live, and §20 changes none of them. Re-homing happens only by
re-incorporation: moving the HQ into a DIFFERENT faction's
territory rewrites `home-faction`; same-faction and wilderness HQ
moves do not (a company does not become homeless by building in
the wild). A dissolved home faction leaves the stale pointer in
place and every home-government read falls back to §71's homeless
rule until re-incorporation. If Factions is absent, home reads
degrade to the same homeless fallbacks. Hybrid-founded vs
vanilla-founded is NOT a rule distinction (J10, confirmed):
`founding-server` is metadata read only by the §20.8 collision
tag.

### 20.6 The unified exchange

**J1, confirmed:** "one order book" is §19.2's ONE BOOK OF
OWNERSHIP — the registry. §19's locked valuation-priced,
company-as-counterparty model stands; NO bid/ask matching is
introduced. What unifies is the registry itself: one listing set,
one holder ledger, one price, one price history, one close.

- **Reads (20.6.1):** `listedCompanyIds`, `marketPrice`,
  `citizenShares`, `isListed`, `indicativePrice` (the §19.15
  surface, signatures unchanged — J16) become fresh shared-record
  reads when cross-server is on.
- **Trades (20.6.2):** lock order is fixed — company record lock,
  then listing record lock. Both records are re-read fresh under
  the locks, §19.6's rules run unchanged (the daily trade cap now
  counts a holder's trades on BOTH servers, which is the point of
  unifying `tradedToday`), the external leg moves, the journal is
  written (§20.6.3), both records are written (listing first,
  company second), and the journal is deleted. Any failure before
  the writes refuses in §19's existing voices; the external leg is
  always the refundable leg. `MarketManager.syncSharedPair` runs
  this protocol after every committed core buy/sell.
- **The trade journal (20.6.3, J11, confirmed):** before either
  write, `journal/<tx-uuid>.yml` records {company, listing
  revision-after, company revision-after, treasury delta}. On
  enable and before any close, each server scans the journal:
  both target revisions on disk = fully applied (delete); only
  the listing applied = ROLL FORWARD the company treasury delta
  under rule 3, exactly once (idempotent — keyed on the recorded
  revision-after); neither applied = discard (the external leg
  was refunded or never moved).
- **Payout intents (20.6.4, J7, confirmed):** citizen dividends
  for a citizen homed on the other server, and faction-holder
  dividends for a faction whose record lives on the other server,
  are written as payout intents (`payouts/<home-server>/<uuid>.
  yml`) instead of paying directly. The listing learns a citizen's
  home server at their first `citizenBuy` (the calling server IS
  the citizen's home). The home server drains its inbox on the
  minute tick and at the close: citizen intents pay via the NPCs
  purse seam, faction intents via the Factions treasury seam. A
  drained intent is deleted (the delete is the commit); a failed
  drain leaves the intent in place — money waits, it never
  evaporates. Player dividends pay directly (shared Vault
  wallet); company-holder dividends credit the shared record.
  Garnishment is judged by the paying server against its own §18
  book (the per-server bank book's named limit). A dividend
  intent is FUNDED before it is written: the treasury withdraw
  lands first, and a failed intent write refunds it in full — an
  unfunded intent never reaches an inbox. The drain itself is
  claim-first (S2): before paying, the drainer journals a payout
  CLAIM (`payout-claims/<home-server>/<uuid>.yml`) carrying the
  full intent payload plus the payer-side balance read in the
  same breath, then deletes the intent (the delete is the
  commit), then pays, then clears the claim; a failed pay
  releases the claim and restores the intent under its original
  UUID. Claims left by a crash are reconciled before any new
  payment (`CrossServerMath.payoutClaimVerdict`): a claim whose
  intent still exists is STALE (the pay was never attempted) and
  is dropped; a claim whose intent is gone settles against the
  recorded balance — a balance already carrying the payment is
  ALREADY_PAID (clear the claim, pay nothing), anything else is
  PAY_NOW (money never evaporates breaks every tie toward
  paying, and the paid claim is logged).

### 20.7 The one close

§19.10's order stands, but the close runs ONCE for the unified
market. **Runner: hybrid primary, vanilla standby** (J5,
confirmed; `cross-server.close-primary-server`). At the 04:00
America/Detroit beat the primary claims the close by creating
`close/<date>.yml` (atomic create-if-absent — the filesystem is
the arbiter) with state CLAIMED, runs §19.10 against the shared
records, and stamps DONE with the per-close summary. The standby
checks after `cross-server.close-standby-grace-minutes` (default
15): no claim, or a CLAIMED file past the grace (stolen, logged),
⇒ the standby claims and runs it. A DONE file ends the matter for
both, and heals the standby's local close stamp without re-running.
Both down at the beat: whichever server enables first after the
beat runs the missed close during its daily cycle before opening
trading — never skipped, never doubled; every listing carries
the close date it was last closed at, and a step that sees
today's date already applied skips that listing. §18 servicing
stays per-server; payday/strike/pushout timers are OWNER-run per
company; claim upkeep is run by the server holding the claims,
charging the shared treasury under rule 3 for its own claims only
(J15, confirmed). The Director/NPC machine step runs inside the
one close on the close runner; a Director whose faction lives on
the other server does not trade in that close (named gap, §20.11;
brief 5 removes it).

### 20.8 Migration — the one-time merge (offline, both servers stopped)

Built, NOT run: `store/MigrationTool` (offline driver) +
`logic/MigrationMerger` (pure merge). The merge is a UNION — a
company exists on exactly one server, so nothing needs arithmetic
to merge losslessly. Steps: (1) stop both servers, back up both
data folders; (2) convert every company to a shared CompanyRecord
(physical slice → its server's `companies-local.yml`, holdings
index built from it, founding/owner = origin server — refined by
HQ location per §20.4, home-faction = the faction owning its HQ
claim on its origin server), every listing to a ListingRecord,
bank books untouched; (3) collision report PRINTED BEFORE
ANYTHING INSTALLS — company UUID collision HALTS; display-name
collision: **both companies keep their names** (J4, confirmed),
colliding names only carry a `[Hybrid]`/`[Vanilla]` founding tag
on unified surfaces, and ambiguous bare-name resolution refuses
and lists both with tags + short UUIDs (tag/UUID resolution
always works; `CompanyManager.nameMatches` +
`CompanyManager.displayNameOf`, used by both the GUI and text
legs — §20.13 pin 18); player-membership collisions resolve by
**seniority** for board/employees (J8, confirmed — the earlier
joined-at survives, the drop is reported and the player notified;
board seats carry no joined-at in the model, so a board seat's
seniority is its company's founding stamp — build judgment call
B1, §20.15), while a **CEO collision HALTS the merge** for a
manual call in the offline window; share holdings are property
and are NEVER touched; (4) zero-loss verification, printed:
per-merge treasury sum, member count (net of reported seniority
drops), outstanding shares and escrow totals must match the
sources EXACTLY or nothing installs; a citizen-UUID collision
across the two books also halts; (5) install + first boot: both
servers start on 1.3.16 with `cross-server.enabled: true` and the
boot log prints the shared-record census. The tool runs report-
only by default; `--install` installs only a clean (non-halted,
zero-loss) merge. The live merge executes in the deploy window,
never from the plugin's enable path. Rollback = restore the
pre-merge backups and the 1.3.15 jars; the shared directory is
new state and is simply unmounted.

### 20.9 Seams — what every other plugin sees

- **NPCs — MarketHook:** `listedCompanyIds()` / `marketPrice(UUID)`
  / `citizenShares(UUID,UUID)` / `citizenBuy(UUID,UUID,int)` /
  `citizenSell` / `isListed` / `indicativePrice` — signatures
  UNCHANGED (J16, confirmed: NO NPCs version bump). All become
  fresh shared-record reads; a citizen on EITHER server sees and
  buys into the one market. Citizen dividends route via §20.6.4
  payout intents; Companies' home-server instance pays the purse
  through the existing NpcsHook — NPCs changes nothing, and no
  hook parameter was added: the citizen's home is the server
  whose NPCs instance calls `citizenBuy`, which is the server
  Companies is running on when called.
- **NPCs — CompaniesHook (§56.5/§71/§72):**
  `companyTreasuryWithdraw` / `companyTreasuryDeposit` /
  `CompanyInfo` — same reflective signatures, now on
  `CompanyManager` as rule-3 transactional writes/reads on the
  shared record when cross-server is on (exactly the pre-§20
  local behaviour when off). A §71 donation or §72 contribution
  judged on hybrid lands in the same treasury a vanilla surface
  reads. `CompanyInfo`'s HQ fields come from the shared record +
  the holdings index (`Company.hqClaimKey`, unchanged).
- **§71 seams and the 1.3.15 item guard:** untouched —
  `recordCompanyGift` (NpcsHook + CompanyManager.bookCompanyGift)
  and the Contract delivery-item guard keep their exact shipped
  behaviour; the §20 build changed no §71/§72 signature or rule.
- **Factions (brief 5):** dependency flagged, Factions' half NOT
  designed here. Until brief 5, a faction UUID exists on one
  server only: a cross-server grant displays from the shared
  company record but its granting faction's current government
  cannot be judged on the other server — home/cross government
  reads fall back to the homeless rule and say so. When brief 5
  lands, every such read resolves on both servers with NO
  Companies change (records already store bare faction UUIDs).
- **Justice:** registry reads are fresh shared reads from either
  server; escrow execution is a transactional write. Garnishment
  at payout is judged by the paying server against its own §18
  book (§20.6.4's named limit).
- **Core / Races:** no seam change; company tier is computed from
  the shared record (treasury + holdings-index claim counts)
  identically on both servers.
- **MC Bridge / BlueMap:** events fire from the acting server with
  its origin tag (structural-intent outcomes fire from the
  owner); each server renders markers for HQs physically on it,
  named from the shared record. No change in shape.

### 20.10 Failure modes + recovery

Implemented as the brief's table: stale lock (30s default, steal
logged with the dead lock's writer + age; the revision check
behind the lock is the real guard); both-servers-claim race (lock
+ revision — one wins, the loser aborts, reloads, retries once,
then refuses honestly; the close claim is create-if-absent);
clock skew (irrelevant to correctness — revision counters and
claim files, never timestamps); record lost/corrupt (quarantine,
reads as ABSENT, restore the single record from the nightly
shared-directory backup); **shared directory unmounted at boot ⇒
local-only DEGRADED mode** (J12, confirmed): shared-record actions
refuse with a named message, local physical surfaces run from the
local file, the plugin retries the mount on the minute tick and
recovers without a restart — it NEVER falls back to writing a
private companies.yml; owner server down (transactional life
continues on the survivor, structural acts queue as intents, the
close falls to the standby); crash mid-trade (the journal rolls
forward or discards on next enable, before trading opens);
payout-intent backlog (intents accumulate, amounts are final,
drain is idempotent — the intent UUID is the payment's identity,
kept true across a crash by the §20.6.4 claim journal).

### 20.11 Honest gaps (named, not silent)

1. Same-second contention is real: occasional retry-refusals on
   the same record from two servers (§20.1).
2. Cross-server Director trading waits on brief 5 (§20.7).
3. Cross-server garnishment waits on a unified bank book.
4. The unified bank book remains a follow-on design, deliberately
   out of v1 (§20.2). The unified contract board landed in 1.3.19
   (§22).
5. Holdings-index lag is the acting server's write itself
   (sub-second in practice, not promised zero).
6. Citizen home-server is learned, not declared: a citizen who
   has never bought has no home stamp; estate settlement
   (§19.15) stays a per-server NPCs-driven probe executed by
   whichever server's NPCs reports the death, writing the listing
   transactionally — a dead citizen's shares never depend on the
   home stamp.
7. Structural-intent execution runs through the manager paths
   with their actor gates, so a filed disband/list/delist waits
   for its actor to be online on the owner server; the intent is
   never executed by fabricating an actor, and aged intents are
   reported, never dropped (build judgment call B2, §20.15).

### 20.12 Config (all under `cross-server:`)

```
cross-server.enabled: false            # migration flips it on; false = the per-server books, bit-for-bit
cross-server.server-id: ""             # REQUIRED when enabled: hybrid | vanilla (enable refuses if unset)
cross-server.shared-dir: ""            # REQUIRED when enabled: path of the bind-mounted shared directory
cross-server.lock-stale-seconds: 30
cross-server.revision-retries: 1       # spine rule 3's "retry once" - config-shaped, not a second retry loop
cross-server.close-primary-server: hybrid
cross-server.close-standby-grace-minutes: 15
cross-server.structural-intent-max-age-hours: 72   # older intents are reported to admins, never silently dropped
cross-server.name-collision-tag: true
cross-server.payout-drain-per-tick: 50
```

No §19.13 `stock-market.*` value moves. No §15 knob moves.
`cross-server.enabled: false` is the pre-migration and rollback
posture: 1.3.16 with the flag off behaves exactly as 1.3.15.

### 20.13 Tests (pins)

Suites finish at **276/276 per variant** (210 baseline + 36 §20
pins + 19 fix-wave pins + 11 pre-migration tail pins),
in `CrossServerMathTest` (13), `RecordCodecTest` (6),
`SharedRecordStoreTest` (16, temp-dir two-store fixtures = the
two servers) and `MigrationMergerTest` (6): codec round-trips
byte-stable with stamps, missing stamps rejected; revision gate
(mismatch writes NOTHING, retry-once lands, refusing mutator
writes nothing); lock discipline (fresh blocks, stale steals,
company-before-listing the only trade order); trade pair commit
+ conservation across writers; journal roll-forward exactly once,
discard, committed-delete; close claim single-winner, stale
steal, DONE terminal, per-listing close-date skip; payout intent
pay-once / undrained-waits; structural intent files without
touching any record; membership visibility + one-company rule
against the other server's writes; home-government rules (J9);
migration conversion totals EXACT (MecCorp-shaped vanilla company
+ listed hybrid company with escrows), slices/index right, name
collision tagged-not-renamed, seniority drop reported, CEO /
UUID / citizen collisions HALT; degraded mode refuses with no
local fallback file created; §19.15 seam parity and the §71/§72
treasury seam are signature-unchanged code paths (the same
methods, shared-backed when enabled). Pin 18 (parity): both GUI
and text legs render company names through
`CompanyManager.displayNameOf` and resolve names through
`CompanyManager.nameMatches`, so collision tags and ambiguity
refusals cannot diverge between legs. Tail pins (pre-migration,
cross1 re-audit carry): the payout-claim verdict table and the
claim lifecycle — claim-commits, release-restores-under-the-
same-UUID, crash-before-pay pays exactly once, crash-after-pay
never repays, stale claim drops (`CrossServerMathTest`,
`SharedRecordStoreTest`); the manager wiring — setHq's degraded
refusal (N1), refreshCompany's dirty guard (N2), the
claim-first drain and the funded-first intent writes (S2) —
in `TailFixWiringTest`; pin 18's GUI routing itself in
`GuiNameParityTest`.

### 20.14 Version

- **Companies 1.3.16 / 1.3.16-hybrid1** (both variants,
  byte-identical except the plugin.yml version string): shared
  stores + spine, layer split, unified MarketManager, one close,
  migration tool. (Supersedes the brief's 1.3.14 plan — see the
  header note.)
- **NPCs: NO version bump** (J16) — its reflective seams are
  signature-stable; it consumes §20 unchanged.
- **Factions / Justice / Core / Bridge: no bumps.**
- Deploy follows the house train: build → test both variants →
  stage → offline migration window (both servers stopped, Tyler
  present for the CEO-collision report if any) → boot census
  verified on both. NOT deployed by this build.

### 20.15 Judgment calls

The brief's calls, all confirmed implemented: **J1** "order book"
= §19.2's registry, not a matching engine. **J2** owner follows
the HQ. **J3** CEO changes transactional; only
create/dissolve/list/HQ-move owner-only structural. **J4** name
collisions: both keep the name, `[Hybrid]`/`[Vanilla]` tag on
colliding names only, ambiguous resolution refuses + lists both.
**J5** close: hybrid primary / vanilla standby, 15-minute grace,
claim-file arbitration, first-up catch-up. **J6** contract board
+ bank book per-server in v1; only equity escrows cross. (The
contract board half is superseded by §22 in 1.3.19.) **J7**
cross-server citizen/faction payouts via per-server payout-intent
queues. **J8** migration membership collisions by seniority;
CEO collisions halt for a manual call. **J9** home government =
the home faction's LIVE government; wilderness HQ moves never
orphan. **J10** founding server is metadata, not a rule axis.
**J11** two-record trades use the write-ahead journal with
roll-forward. **J12** shared-dir failure degrades to refusals,
never a local fallback book. **J13** stale-lock timeout 30s,
steal logged. **J14** holdings index (counts + HQ server) in the
shared record; chunk-level facts never copy into shared state.
**J15** §18 servicing, payday and upkeep partition by owner /
physical location. **J16** no NPCs bump; seams signature-stable.

Build judgment calls beyond the brief (numbered for reversal):
- **B1 — Board-seat seniority in the merge** uses the company's
  founding stamp (`createdAt`), because the model records no
  joined-at for board seats (employees carry the real joined-at).
  Reversal: record board joined-at in a future section and the
  merger reads it instead — one field.
- **B2 — Structural-intent execution waits for its actor** to be
  online on the owner server, because execution runs through the
  same manager paths with their actor gates (§20.9's parity law)
  rather than a fabricated console actor. Intents are visible
  (`/company admin structural`) and aged intents are reported,
  never dropped. Reversal: an admin-force drain subcommand.
- **B3 — Shared records serialize as sorted `key<TAB>value`
  lines** (the RecordCodec flat maps), not nested YAML: the spine
  needs byte-stable, diff-able, Bukkit-free records, and the
  per-server books keep their YAML shape untouched. The `.yml`
  extension is kept so the shared directory reads as house data.
  Reversal: a YAML codec behind the same RecordCodec maps.
- **B4 — Faction-dividend intents route to "the other server"**
  when the faction is not resolvable locally: in a two-server
  world the faction's home is the other server by elimination.
  Brief 5 (unitary factions) deletes this branch. Reversal: none
  needed beyond brief 5.
- **B5 — With cross-server enabled, the managers boot FROM the
  shared records** (shared entities/listings replace local copies
  at load; local physical slices re-attach from
  `companies-local.yml`), and every committed trade/treasury seam
  mirrors its pair into the shared book through the journal
  protocol; with the flag off none of this code runs. Reversal:
  the flag itself.

## 21. Corporate HQ law — an HQ must exist, and its placement is judged (Companies 1.3.17, 2026-12-06, Tyler's order)

Tyler's order, 2026-12-06: "allow a corporate office hq to must exist in faction territory depending on faction type and relation to company / who owns company etc." This section is that law. It does not replace §2/§3/§7 — it is the placement layer that sits on top of them and names, for the first time, the one question §3 and §7 answered only in pieces: **may this company designate an HQ here?**

**The existence rule.** A company must have an HQ to build on its territory: the industry-site builds of NPCs §80 refuse a company whose HQ cannot be judged lawful (no HQ claim and no home-faction anchor reads as *no HQ*, and no HQ means no site). Founding a shell company still needs no land — incorporation (the first claim, which auto-designates the HQ under §2) is where the law first bites, exactly as §7's charter rows always implied.

**The relation axis.** Judged against the faction owning the HQ's territory:

- **STATE** — the faction's own company: anchored in its home faction and led by no player account (the state and NPC companies the faction's own machinery chartered into being; NPCs §25.8 state companies are the archetype).
- **MEMBER** — the company's CEO belongs to that faction ("who owns the company" is the CEO, §1/§4).
- **FOREIGN** — neither.

**The matrix** (`logic/HqLawMath` defaults, tunable per cell under `hq-law.<gov>.state|member|foreign` in config; verdicts proven by `HqLawMathTest` over all 11 governments × 3 relations):

| Government | STATE | MEMBER | FOREIGN |
|---|---|---|---|
| Fascist | free | **charter** | **charter** |
| Monarchy | free | **charter** | **charter** |
| Theocracy | free | tenancy | tenancy |
| Feudal | free | tenancy | tenancy |
| Junta | free | tenancy | tenancy |
| Technocracy | free | free | tenancy |
| Republic | free | free | tenancy |
| Collective | free | free | tenancy |
| Oligarchy | free | free | tenancy |
| Warband | free | free | tenancy |
| Anarchist | free | free | free |

Wilderness (no territory faction) is always free. The charter rows are §7's granted-status rows verbatim — Fascist corporatism and the royal charter were always *incorporation* instruments; §21 extends them across the relation axis (a member's company is as chartered as a foreigner's: corporatism charters its own first). The tenancy rows name §3's grant as the designation instrument where no charter instrument exists: the theocracy's clerical licence, the feudal lord's fealty grant, and the junta's revocable favour are all, mechanically, the leadership's per-company grant. The open governments free their own members (a citizen's company is domestic) and ask the foreigner only for the §3 grant. The anarchist row is §7's: no permission regime exists to ask with.

**Enforcement points** (and only these — §21 is not a standing audit):

1. **Incorporation** — the first claim (which designates the HQ) is judged on the matrix. This supersedes the pre-1.3.17 climate-only charter check at that point, whose Fascist/Monarchy outcomes the matrix reproduces.
2. **Relocation** — `/company sethq` is a fresh designation and is judged the same way (the pre-1.3.17 check there was likewise charter-only).
3. **Industry sites** — NPCs §80 consults `CompanyManager.hqLawVerdict(companyId)` before starting a site or office build: the verdict over the company's *current* HQ (its HQ claim's landlord, or its home-faction anchor for claim-less NPC companies). Wilderness HQs judge free.

**Grandfathering.** The law is never applied retroactively. A company already holding an HQ when 1.3.17 lands — MecCorp, the Argutus state miner, every live company — keeps it untouched; §21 speaks only at the next founding, relocation, or site build that company attempts. Nothing in this section seizes, evicts, or flags an existing HQ; §3 revocation and §17 keep their own processes for that.

**The corporate office.** The HQ's physical seat is the CORPORATE_OFFICE build of NPCs §80 — a real structure raised by builders on the HQ territory once the site law above is satisfied. §21 governs *whether* it may stand; §80 governs the building of it.

## 22. The cross-server contract board (Companies 1.3.19, 2026-12-07, Tyler's order)

Tyler's order, 2026-12-07: "please make contracts cross argutus
server possible." This supersedes the §20.2 scope line (J6) that
kept the §6 board world-bound in v1: the board is now ONE board
across the hybrid and vanilla servers, on the §20 spine, like
the company entities and the equity registry before it. The bank
book (§18) is untouched and stays per-server.

### 22.1 Shards + the migration

A contract is a shared record: `contracts/<contract-uuid>.yml`
in the shared directory (§20.3), a ContractRecord carrying every
field of `model/Contract` plus the spine stamps and the
origin-server tag (22.2), serialized by `logic/RecordCodec`
alongside the company/listing codecs. On the first 1.3.19 boot
with the shared book available, each server migrates its own
local `contracts.yml` into the book (`store/ContractMigration`):
create-if-absent per record; a local id that is already sharded
is dropped - **the shard wins** - and the collision is logged
(contract ids are random UUIDs, so a collision is the same
contract carried to both boards, never two different jobs). Once
a server's migration completes with no failures it empties its
local file, and `contracts.yml` is never written again while the
spine is on (the J12 posture: no local fallback book to fork).
A failed install keeps its local copy and retries next boot.

### 22.2 One board, physical delivery, the origin tag

Both servers list the same contracts: the in-memory board is a
view over the shards, refreshed fresh-from-disk at board renders,
at the minute tick's reconciliation and before any act judges a
contract (spine rule 1, the `refreshCompany` discipline). Every
record carries `origin-server` - the server-id it was posted on
(postings stamp it at creation; the migration stamps local
records with their own server). The GUI lore and the
`/company contract list` text print the tag, and a DELIVERY
contract viewed from the other server says where its chest is:
**delivery is physical** - the designated delivery chest
(§6/1.3.4 stamp: origin town + `world;x;y;z`) exists on the
origin server, the deposit-only chest guard arms only there
(`deliveryContractFor` skips foreign-origin records), and an
acceptor on the other server travels there to deliver into it.
The inventory-carry delivery command works wherever the hauler
stands, as before. A shard naming an item the reading server
cannot resolve (a modded item read on the vanilla server) still
decodes and lists - the codec's restore path skips the
delivery-item guard, which continues to refuse acceptance and
delivery, naming the item, on any server that cannot resolve it.

### 22.3 Single-winner transitions

Accept, completion-confirm, cancel, expiry, the disband
fallbacks and delivery credit are state transitions on the
shard under fresh-apply-then-mutate: the fresh record must
still stand in a state the transition can be claimed from
(`ContractMath.transitionClaimable` - ACCEPTED only from OPEN,
COMPLETED only from ACCEPTED, CANCELLED/EXPIRED from either live
state) and the write lands through the store's lock + revision
gate. Exactly one server wins a race; the loser converges its
local copy on the disk truth and refuses cleanly ("just taken",
"already settled") with **no money moved**. Money moves only on
a won claim, and it moves through the shared seams as before -
player wallets through the one Vault economy, company payouts
into the shared treasury record, faction legs through Factions'
unitary book - so a completion claimed on the non-origin server
pays exactly as one claimed at home. Delivered counts merge on
the fresh record (`ContractMath.mergedDelivered`): two haulers
on two servers add to one tally, only the write that crosses
the quota flips the record to COMPLETED (so only that server
pays), and a delivery that loses the race credits nothing - the
command path hands the un-credited items back to the hauler.

### 22.4 The escrow model

Unchanged in substance, now stated for the shared board: the
escrow is not a balance anywhere. The reward leaves the poster
at post time (wallet / company treasury / faction treasury) and
the record's `reward` figure is the whole of the escrow; a won
completion pays it out (with the §6/§7 climate adjustments) and
a won cancel/expiry refunds it, from whichever server claims
the transition. A posting whose shard create fails refunds the
escrow in full and refuses - no shard, no contract, no held
money.

### 22.5 The NPCs seam is unchanged

NPCs' CompaniesHook consumes the same surface it always did -
the `contracts()` map, `save()`, the Contract constructor and
setters - and no NPCs build is required (J16). Companies-side,
the save() publish leg carries map-driven writes to the shards
through the publish gate (`ContractMath.publishTransitionLegal`:
same-state field sync within a live state, or a legal claim
transition; a settled shard never moves again). The Director
undo (remove from map + save) deletes the shard only while the
fresh record is still OPEN; if the peer accepted it in the
window, the contract is restored to the board and the race is
logged. Known residual, stated plainly: the NPC settlement rail
(`npcCompleteDelivery`) pays its treasury deposit itself after
save() returns, outside the gate - if both servers' NPCs settle
the same contract in the same window, the publish refusal is
logged SEVERE-adjacent (warning) but the second deposit is
NPCs' act, exactly as its §39 note already framed exactly-once
as resting on the live record. Within one server nothing
changed; across servers the window needs the same NPC company
settling the same contract on both servers at once.

### 22.6 Degraded posture

With cross-server enabled but the shared directory unreachable,
the plugin starts degraded as in §20.10/J12: the local file (by
then empty in the normal course) is a read view only, every
contract act that would write a shard or move escrow refuses -
posting now included, for every poster type - the expiry sweep
waits, and `save()` writes no board anywhere. On recovery the
resync runs the migration step, publishes map-held records and
refreshes the board from the shards before acts resume. With
cross-server disabled entirely, the board is the local
`contracts.yml` exactly as before 1.3.19.

## 23. Shareholder governance seam (Companies 1.3.21, 2026-12-10 — NPCs institutions wave 3)

Design section 19 (company-influence brief): shares already existed
(section 19 market); this section is the registry-side half of
activating governance. Vote arithmetic, takeover strategy, disclosure
annals and dividend pressure live in ArgutusNPCs SPEC section 92; the
acts that must move the ONE registry live here, on the same trade and
write paths as everything else. Pure math: `GovernanceMath` (tested).

- **System buys**: `companyBuy` / `factionBuy` run a COMPANY / FACTION
  holder through `coreBuy` unchanged — close price, spread burned,
  daily cap, shared-book journal. No Player actor (the citizenBuy
  19.15 posture); players can never reach these paths. This is how a
  named NPC acquirer accumulates a controlling stake and how a Fascist
  state takes its golden share.
- **Collective private-stake cap**: under a Collective home government
  (HQ territory, else home faction) `coreBuy` refuses any private
  holder (PLAYER/COMPANY/CITIZEN) whose post-buy stake would cross
  `stock-market.governance.collective-private-cap-percent` (25) of
  outstanding. The state holder is exempt; the cap binds the one
  trade path, so no buyer class slips it.
- **Fascist golden share**: in a strategic industry
  (`golden-share-strategic-industries`, default miner,banking,hunter)
  under a Fascist home government, any FACTION holding vetoes a
  private `exerciseControl` and a non-state-approved
  `governanceInstallCeo`. The state exercising its own control is
  never vetoed.
- **Vote execution**: `governanceInstallCeo` installs a shareholder
  vote's CEO with the exerciseControl write shape (refresh, old CEO to
  employees, pushout stamp, announce, save). `setPayoutRatioSystem`
  carries dividend-vs-reinvestment pressure into the section 19.7
  dividend policy. `setParentCompanySystem` carries a merger vote:
  the acquirer becomes parent, the subsidiary keeps claims and crew.
- **Poison pill**: `poisonPillDilute` issues authorized-pool shares
  pro-rata to every holder except the raider and the self-holding,
  capped at `poison-pill-max-dilution-percent` (50) of outstanding
  per trigger — dilution, not confiscation; no coin moves.

No locked numbers changed; three new config defaults above.

## 24. Deposit-jurisdiction contract tax (Companies 1.3.22, 2026-12-11)

Tyler's order, verbatim: "make sure taxes are being collected
depending on where the materials are being deposited" + "even if
its a command or gui deposit", corrected same day: "for
command/gui, it still applies to the chest that the materials are
being deposited into". Before 1.3.22 a DELIVERY completion was
taxed at the acceptor company's HQ government (player acceptors
untaxed) and the NPC-director door paid the full reward with no
tax/premium/discount at all.

- **Doctrine (Tyler, 2026-12-11): companies pay taxes where they
  are operating and based.** Based = HQ jurisdiction (charter,
  climate, state levy, government tools - as today). Operating =
  where the activity happens (contract chest deposit, this
  section; exchange sale at the seller's chunk, section 12). A
  tax paid to a faction that is neither is a defect.
- **One jurisdiction, every door.** The materials land in the
  contract's designated delivery chest, so the physical chest
  door, `/company contract deliver` and the GUI Deliver button all
  judge tax jurisdiction at that chest's claim owner. The actor's
  location is never the jurisdiction. Rate = that faction's
  government climate `tax-rate` (section 7 table, unchanged);
  wilderness chest = no collector, rate 0.
- **Tax lots.** Every actually-credited deposit records a lot
  (jurisdiction faction id + government id at deposit time +
  credited units), merged by jurisdiction, persisted in the local
  store and the shared shard (`tax-lots`, RecordCodec), absorbed
  and merge-preserved under the section 22 revision gate (lots
  only grow; a stale copy never regresses them). A cross-server
  race loser credits 0 and lots nothing; refunded items lot
  nothing. Lots spanning jurisdictions (chest re-stamped or claim
  changed mid-contract) apportion: completion tax =
  `fundedTotal x sum(lotUnits / amount x lotRate)`, each
  jurisdiction paid its slice into its faction treasury
  (`DepositTaxMath`, pure, tested). Slices round to the cent;
  net + slices == funded total exactly. A slice whose treasury
  deposit fails refunds to the payer (LOW-6 pattern), never
  destroyed, never announced as collected.
- **Unstamped contracts** (no delivery point, or a point this
  server cannot judge - peer-server chest, unloaded world) have no
  chest to judge: poster jurisdiction (faction poster = that
  faction; company poster = its HQ faction; player poster = their
  faction), else acceptor HQ, else wilderness.
- **Legacy share.** Units delivered before 1.3.22 carry no lots;
  that share is judged at the stamped chest if present, else
  acceptor HQ, else wilderness. No tax escape, no retroactive
  repricing of completed contracts; old records load clean.
- **Player acceptors** on DELIVERY contracts pay the same
  deposit-jurisdiction tax (net deposit, slices to jurisdiction
  treasuries, failed slice refunded to the player). SERVICE
  contracts are unchanged (company: HQ tax; player: untaxed) -
  the ruling is about materials. Gift-declared waiver (section
  71) unchanged: no tax on a gift.
- **NPC director door.** `CompanyManager.npcCompleteDelivery`
  is the public settlement API: live-record guard (ACCEPTED +
  DELIVERY + acceptor company match), exactly-once claim on the
  shard, real completion (tax/premium/discount). Remaining units
  lot at the stamped chest, else acceptor HQ (materials come out
  of company storage - documented fallback). ArgutusNPCs 1.5.56
  routes through it reflectively, falling back to the old
  full-reward seam only when the method is absent (older
  Companies jar), with a loud warning. The NPCs section 92.2
  foreign-firm tariff is a separate levy and is untouched.
- **Surfaces.** Completion announce names the tax and collecting
  faction(s). Deposit feedback on all three doors names the
  jurisdiction and rate identically; no new GUI screen.

No locked numbers changed; no new config.


## 25. No burned money (Companies 1.3.23, 2026-12-11)

Tyler's ruling, verbatim: "never let the money just disappear /
make it go where it is meant to go." Doctrine: **every charge names
its recipient; payer debit == recipient credit exactly; a failed
credit refunds the payer (LOW-6 pattern), logged, never destroyed.**
True design sinks are not silently rerouted — they are listed for
Tyler's ruling in the wave BUILD-NOTES.

Fixed in this section (superseding the named sinks):
- **Claim upkeep + tribute** on a landlord's land is paid to that
  landlord faction's treasury (pro-rata slice of what was actually
  paid on shortfall; announce names recipient(s)). The wilderness
  upkeep slice has no recipient and remains a flagged sink.
- **Claim cost** on a landlord's land goes to the landlord.
- **Contract escrow fee** (`contracts.escrow-fee-percent`) goes to
  the poster-jurisdiction faction treasury (player: own faction;
  company: HQ faction; faction poster: itself). No jurisdiction =
  fee waived, never burned.
- **Loan origination fee** is the bank's income (bank treasury),
  superseding the section 18.2 burn.
- **Late penalty** is paid in full to the lender, superseding the
  section 18.2 penalty-burn share (`banking.penalty-burn-share` is
  now inert for routing; both legacy shares land on the lender).

Still burned by design, awaiting Tyler's ruling (not changed here):
share-market spread (section 19.6), wilderness claim upkeep/cost,
espionage mission costs, company-debt repayment (creditor untracked).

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

## 26. Route all sinks (Companies 1.3.24, 2026-12-11)

Tyler's ruling 14:29 EST: route ALL remaining sinks to their meant
recipients (superseding the "still burned" list in section 25).
Doctrine unchanged: debit == credit exactly, every charge announces
its recipient, a failed credit refunds the payer or queues in the
endowment fund, never destroyed. No amounts retuned.

- **Endowment fund (additive record):** each company carries an
  `endowment-fund` (public-works endowment), separate from the
  spendable treasury so routed costs stay real. Absent on old
  saves/records = 0; rides the shared record + local YAML; swept to
  the CEO on dissolution.
- **Share spread (19.6):** buy and sell spread goes to the target
  company's HQ faction treasury (HQ claim owner, else home-faction
  anchor); with no jurisdiction it credits the target's endowment
  fund (inside the pair mutation on the shared book). The trade
  result names the recipient in command and GUI.
- **Wilderness claim upkeep/cost:** no landlord, so the slice goes
  to the company's HQ jurisdiction treasury if it has one, else its
  endowment fund. Upkeep allocation is exact pro-rata across all
  creditor slices (landlords + wilderness), debit == credits.
- **Espionage intel 100 / siphon 250:** paid to the target's HQ
  jurisdiction treasury (the intel broker / target jurisdiction),
  else the target's endowment fund. Named in the mission result.
- **Debt creditors tracked (additive):** upkeep shortfall records
  who each unpaid slice is owed to (`debt-creditors`: landlord
  factions, HQ jurisdiction, or endowment); a loan default records
  the lender (company/faction/player). `debt pay` and debt buyout
  pay those creditors pro-rata and announce them; a failed credit
  refunds the debtor (pay) or queues in the endowment fund
  (buyout). Legacy untracked debt pays HQ jurisdiction, else
  endowment.

## 27. Company towns (Companies 1.3.25, 2026-12-11)

Tyler's order: "allow companies to setup company towns". The town
record lives in ArgutusNPCs (host-faction Town + company ownership
overlay, citizens, wage/rent/tax policy, Director machinery);
Companies owns the company side of the contract. A company town is
**administered, not sovereign**: it sits inside a host faction's
territory (or, founded in the wilderness, under the company's HQ
jurisdiction as host), and host law and host taxes apply to it
exactly as to any town of that faction. The company administers —
policy, treasury, rename, transfer — it does not secede.

- **CEO authority:** only the CEO founds or administers a company
  town (board/employees see the GUI tile as CEO-only lore; the
  click re-judges the role fresh). NPC/state-led companies stand
  on equal footing: an NPC-director company's town is administered
  by the Director through the same NPCs surface, judged by the
  same facts.
- **Charter endowment, no burned money:** founding moves the
  charter endowment (amount is ArgutusNPCs' config) from the
  company treasury into the town purse through the existing
  treasury seam — debit == credit, announced, never destroyed
  (sections 25/26 doctrine). Host consent rides the instruments
  Companies already records: tenancy grants, charters, CEO
  membership of the host.
- **Dissolution -> independent town:** when a company dissolves
  (any door: CEO, admin, nationalization, debt buyout),
  `disbandCompany` first notifies NPCs reflectively
  (`NpcsHook.companyDissolved` -> `NpcManager.onCompanyDissolved
  (companyId, companyName)`) BEFORE the record is removed, so
  NPCs can still read the facts. NPCs converts the town into an
  independent host-faction town; the company purse lands in the
  town pool, never destroyed. Absent or pre-SPEC-27 NPCs logs
  once and never blocks dissolution.
- **Facts contract:** `CompanyManager.companyTownFacts(UUID)`
  returns null for no such company, else exactly: `name`,
  `ceo` (uuid string), `treasury` (Double), `hqFactionId`
  (jurisdictionOf — HQ claim faction, else home-faction anchor;
  "" if none), `tenancyGrants`, `charters` (faction uuid lists),
  `claims` (this server's chunk keys), `npcCeo` (heuristic:
  npcBank flag, CEO is a known NPC citizen, or CEO uuid never
  played — ownerFaction alone does not mark a player CEO).
  Cross-server fresh: local copies refresh from the shared book
  (refreshCompany), peer-only companies read fresh from it.
- **Command surface:** `/company town <args...>` forwards to
  `NpcManager.companyTownCommand(playerId, args)` and prints the
  returned lines; subcommands live NPCs-side: `found <name>`,
  `list`, `info`, `policy`, `treasury`, `rename`, `transfer`,
  `dissolve`. NPCs absent = one clean refusal line. The GUI hub
  tile "Company towns" (member branch) opens the same surface
  (`company town list`) for the CEO.
- **Config:** `company-towns.enabled` (DESIGN DEFAULT on) gates
  the command and the GUI tile only; the facts and dissolution
  seams always answer, so a town founded before a toggle-off
  still goes independent cleanly if its company dissolves.

## 28. Company-founded sovereign factions (Companies 1.3.26, 2026-12-11)

Tyler's ruling: companies may found sovereign factions, under
company-friendly governments only; a company town (SPEC 27)
matures by charter into a faction whose capital is the town, the
CEO its founding leader. The core engine — faction founding,
capital conversion, host-land carve, purse routing — lives in
ArgutusNPCs behind the reflective contract on NpcManager:
`charterTownFaction(UUID actor, String townIdOrName, String govId,
boolean secede, boolean dissolveCompany) -> String` and
`charterableGovernments(String kind) -> List<String>`. Companies
owns the CEO gate, the government list, the confirm, and the
dissolve marking. NPC/state-led companies charter through the
Director on the NPCs surface, judged by the same facts.

- **Company-friendly governments:** oligarchy (climate: 1% tax,
  the lightest hand), technocracy (the council is the board —
  rule by the company's experts under the certification regime),
  republic (seizures barred; corporate policy by ballot lets the
  company shape its own law), junta (1.25x contract premium — the
  company as state arsenal). Refused: fascist/monarchy/theocracy
  (charter or faith demanded), feudal/warband (tribute and oath),
  collective (collectivizes), anarchist (no state at all).
  Config `company-charter.governments` overrides the local list;
  the effective list is the local list intersected with NPCs'
  `charterableGovernments("company")` when NPCs answers — NPCs
  can narrow, never widen, so a theocracy never leaks in.
- **Command:** `/company charter <town> <government> [secede]
  [dissolve]` — CEO-only, judged locally before the quote and
  re-judged at execution. The verb is shared with the older state
  action: `charter grant|revoke <company>` is unchanged (second
  token grant/revoke always routes there; a town literally named
  "grant ..." charters through the GUI — named limit). Two-step
  confirm (RepeatConfirm, 30s, keyed to the exact
  town/government/flags): the quote shows the 25,000 DESIGN
  DEFAULT endowment moving company treasury -> faction treasury
  (never burned; charged NPCs-side, the quoted constant must be
  kept in step), the secession cost note (carve = cost routed to
  the host, exact sum judged NPCs-side; no secede = host consent /
  lawful land only), and the state-linked vs dissolve choice.
  Defaults are conservative on both axes. NPCs absent or
  pre-SPEC-28 = one clean refusal, nothing armed, nothing moved.
- **GUI:** member-hub tile "Charter sovereign faction" (slot 35),
  CEO-enabled, CEO-only lore otherwise; the charter screen picks
  town (chat prompt), government (picker with climate reasoning),
  secede/dissolve toggles, then the shared confirm screen with
  the same quote lines as the command. Every click re-judges CEO.
- **Dissolve-into-faction, defensively:** the seam returns a
  human message, so Companies marks the record ONLY on a message
  that reads as success (founding marker present, no refusal
  marker — `CompanyCharterMath.succeeded`): additive fields
  `chartered-faction` (town label) and `dissolved-into-faction`
  (codec + local YAML + absorb; absent on old records = never
  chartered), saved before the ordinary CEO disband runs (a
  cross-server filed disband carries the mark to the owner). Any
  refusal, absence or ambiguous answer leaves the company exactly
  as it stood — failure never dissolves. Named limit: an
  ambiguous success message leaves the company standing
  state-linked beside its faction for the CEO to disband by hand.
  NPCs' purse routing stands; Companies moves no charter money,
  and any treasury NPCs leaves behind dies with the record as in
  an ordinary disband (endowment still sweeps to the CEO, SPEC
  26). A dissolving-into-faction company sends NO SPEC 27 town
  notice — its town is a capital, not a town going independent.
- **HQ jurisdiction inherits the town (Tyler, 2026-12-11 15:20):**
  depending on where the company HQ is, that faction gets the
  town automatically if the company disbands. `companyTownFacts`
  `hqFactionId` is therefore the faction owning the HQ LOCATION
  ("" when the HQ is in the wilderness or absent — superseding
  SPEC 27's jurisdictionOf/home-anchor reading; the anchor does
  not count), and the dissolution notice carries it:
  `onCompanyDissolved(companyId, companyName, hqFactionId)`, so
  NPCs transfers the town to the HQ jurisdiction faction, falling
  back to the town's host / independence when "". A pre-SPEC-28
  NPCs jar receives the 2-arg notice as before.
- **Config:** `company-charter.enabled` (DESIGN DEFAULT on) gates
  the command and the GUI tile; `company-charter.governments`
  overrides the friendly list (empty = defaults; disable via the
  toggle, not an empty list).
- **Builder industry (Tyler, 2026-12-11 15:23):** `builder`
  (Construction & Building) joins the Companies industry registry
  beside banking — a company capability, not a Core job (no skill
  bucket, no break-block work event; building is placement work
  judged NPCs-side), so NPC-founded builder companies validate,
  render and compete here. The NPC-company founding caps
  (max-server 12, max-per-faction-per-industry 2) live NPCs-side:
  no such config or founding check exists in this tree, and none
  is duplicated here.

## 29. One tax rate per government — every tax, NPCs pay too (Companies 1.3.27, 2026-12-11)

Tyler's doctrine: **one tax rate per government/faction type, and
every tax is that rate.** The single source is the climate table
(§7): `ClimateTable` defaults, config-overridable only as
`climate.<gov>.tax-rate`. No tax surface carries its own percentage.

| Government | Rate |
|---|---|
| fascist | 10% |
| monarchy, junta, theocracy, feudal, technocracy, republic, collective | 5% |
| oligarchy | 1% |
| anarchist, warband, wilderness (no faction) | 0% |

**Tax surfaces (all read `climateOf(gov).taxRate()`, all pay the
collecting faction's treasury, all announce amount + rate +
collector, and a failed treasury deposit refunds the payer —
LOW-6, never burned, never announced as collected):**

- **DELIVERY contract tax** (§24): deposit-jurisdiction lots,
  apportioned per credited unit, company and player acceptors
  alike. NPC-director completion (`npcCompleteDelivery`) settles
  through the same `completeContract`, so NPC-led companies pay it
  exactly like player-led ones — verified in this build, no
  separate NPC path exists to exempt them.
- **SERVICE contract tax** (the 1.3.27 fix): previously only
  company acceptors were taxed (at HQ) and player acceptors paid
  nothing — the last escape. Now uniform: a **company acceptor**
  (player-led or NPC-led, no distinction anywhere in the branch)
  is taxed at its **HQ jurisdiction**; a **player acceptor** at
  the **poster jurisdiction** — faction poster = itself, company
  poster = its HQ faction, player poster = their faction; no
  poster faction = wilderness, 0, no collector. One jurisdiction,
  whole funded total (`DepositTaxMath.singleJurisdiction`).
- **Company exchange tax** (§12): government of the chunk the
  seller stands in; 1.3.27 also refunds the slice to the company
  treasury when there is no collector at deposit time (previously
  only a failed deposit refunded), and announces rate + collector.

**NPCs pay:** there is no NPC exemption flag in any tax path.
NPC-led companies pay delivery tax via `npcCompleteDelivery` →
`completeContract`, service tax via the company-acceptor branch,
and exchange tax is taken from the funded gross whoever sells.
A gift-waived contract (§71) pays no tax because the payout itself
is waived — no income, no tax; that is not an exemption.

**Fees are not taxes** (audited 1.3.27, deliberately NOT retuned
to the climate rate — each is a price for a service, paid to a
named counterparty per §25/§26, not a state levy): contract escrow
fee (`contracts.escrow-fee-percent`, default 0, to the
poster-jurisdiction treasury), loan origination fee (to the bank),
loan interest and late penalties (to the creditor), share-market
spread (to the HQ jurisdiction / endowment), espionage siphon
(stolen, not levied). Likewise not taxes: the poster-government
contract-rate premium/discount (§6 pricing), warband
tribute-per-claim (the climate table's flat alternative to a % tax,
already in the table), upkeep subsidy and claim-cost factor
(climate reliefs, not levies), faith premium (a bonus rate).

## 30. Charter history: rent, renewal negotiation, tax farming (Companies 1.3.28, 2026-12-11)

Tyler's order: charter renewal negotiation and tax farming are
things, the symbolic token is an optional thing - "but rent for
sure", "just token item an optional thing". Rent is MANDATORY;
only its token form is optional.

- **Terms record:** per (company, chartering faction), additive on
  the company record (`charter-terms` in the shared codec and the
  local YAML; absent on old records): rent amount, granted-at,
  rent-due-at, renewal-due-at, state ACTIVE/DUE/VIOLATION,
  monopoly-scope flag, violations, arrears, the open renewal
  demand, and the tax-farm contract + ledger. Existing charters
  migrate on the owner server with first rent due ONE PERIOD OUT -
  no retroactive rent.
- **Rent (mandatory):** every `charter-history.rent-period-days`
  (DESIGN DEFAULT 30), company treasury -> sovereign faction
  treasury, amount by government in `charter-history.rent.<gov>`
  (DESIGN DEFAULTS: fascist 1000, monarchy 750, junta/theocracy/
  feudal/technocracy/collective 500, republic 400, warband 250
  tribute, oligarchy 100 legacy-only, anarchist 0/no charter). The
  FIRST period is charged at grant; a company that cannot pay (or
  whose faction credit fails, refunded exact - never burned) is
  refused the charter: no free charter. Oligarchy and anarchist
  grant no new charter. At each due beat the rent auto-debits with
  one retry; a miss records arrears + a VIOLATION, suspends charter
  privileges (state-contract first window, monopoly grants, tax
  farm), and announces amount/recipient; paying arrears
  (`/company charter rent`, GUI, or the NPC API) cures it.
- **Token rent (optional):** `charter-history.token-rent.enabled`,
  DESIGN DEFAULT **false** = coin only. When enabled the CEO may
  pay with per-government token items (`token-rent.item/count.<gov>`,
  DESIGN DEFAULT flavours e.g. feudal/warband LEATHER x2/x4
  elk-skin tribute, monarchy GOLD_INGOT x2); items leave the CEO's
  inventory, the announcement names the token, and coin remains
  always accepted.
- **Renewal negotiation:** at `charter-history.renewal-period-days`
  (DESIGN DEFAULT 90) the sovereign demand is generated by
  government (deterministic bounded math in CharterHistoryMath):
  rent multiplier, one-off fee, conditions label, and monopoly
  scope (fascist/monarchy). The company stance: **accept** (fee +
  first rent at the new rate to the faction treasury), **counter**
  (small fee either way; bounded success chance by government +
  company standing - treasury depth, crew, violation history; a
  landed counter halves the concessions, a failed one leaves the
  demand standing; one counter per renewal), or **relocate**
  (charter ends, HQ eviction grace on the existing path; arrears
  and queued remit become tracked debt to the faction). Republic
  charters are irrevocable and renewal is rent-only - no concession
  extortion; oligarchy/anarchist have no charter and no renewal
  (legacy terms renew rent-only).
- **Tax farming:** faction leadership grants a farm contract to a
  company chartered by that faction (share DESIGN DEFAULT 20%,
  config `charter-history.farm.default-share-percent`, contracted
  bounds 5-40%, term = the renewal period, territory = the
  faction, one farm per faction). While active, taxes collected
  through Companies paths for that faction - delivery deposit tax,
  service tax, exchange tax (SPEC 29 surfaces) - split exact to
  the cent: the contracted share to the farmer's treasury, the
  remainder remitted to the faction treasury; announcements and
  logs name the split. The farm ledger (collected/remitted/kept,
  plus queued remit) lives on the terms record; a share above the
  contracted percent is impossible by construction (the split
  reads the contracted share only). A failed remit queues, retries
  on the charter beat, suspends the farm, and records a charter
  VIOLATION (legitimacy interlock) until it lands. NPC-led
  companies farm and pay exactly like player-led ones.
- **Public API on CompanyManager** (NPCs reflective):
  `charterTerms(UUID) -> Map<String,Object>`,
  `payCharterRent(UUID) -> boolean`,
  `renewCharter(UUID, String stance) -> String`,
  `taxFarmTerms(UUID factionId) -> Map<String,Object>`
  (company-id/share-percent or nulls),
  `creditTaxFarmShare(UUID, double, String) -> boolean`.
- **Surfaces:** `/company charter terms [company] | rent [token] |
  renew accept|counter|relocate | farm grant <company> [share%] |
  farm revoke <company> | farm info` beside the existing
  grant/revoke (reserved words; a town so named charters through
  the GUI), a member-hub "Charter rent & tax farm" tile and screen
  (terms, pay coin/token, renewal stances), and state-target
  charter/farm buttons naming the rent and recipients. All money
  exact, failed credits refund or queue, nothing burned.

## 31. NPC stock market + market-sim wave A (Companies 1.3.29, 2026-12-11)

Tyler's orders: "allow npcs to participate in the stock market",
then "add it" for the full market-simulation list, sequenced:
wave A now (market makers/liquidity, earnings reports, news/
sentiment), wave B later (short selling + margin, bond market,
index funds), wave C later (options, commodity futures, proxy
fights, bank runs/panics + bailout). Waves B/C are NOT built in
1.3.29. All of it: money routed, uniform tax, NPC and player same
rules, no mint, no leverage creation. NPC citizen/company trading
policy lives in ArgutusNPCs (its SPEC 102); this section is the
Companies side: the seams, the maker, sentiment, reports, tax.

- **Public API on MarketManager** (NPCs reflective-optional,
  exact signatures): `companyShares(UUID,UUID) -> int`,
  `companySell(UUID,UUID,int) -> String` (null = success; same
  core trade path/caps/spread/redemption floor as every holder;
  own-share guard consistent with `companyBuy` - a company cannot
  sell its own shares through the seam),
  `referenceValue(UUID) -> double` (settled book value/share, the
  citizen/machine reference; sentiment never enters it),
  `sentiment(UUID) -> double`,
  `applyMarketSentiment(UUID,double,String) -> String`,
  `earningsReportLine(UUID) -> String`, `makerBid(UUID) -> double`,
  `makerAsk(UUID) -> double`, `marketMakerLine(UUID) -> String`.
  Citizen buy/sell (19.15) and `companyBuy` already existed; the
  sell side for companies was the missing leg.
- **Market maker / liquidity (design choice):** a per-listing,
  reserve-backed broker integrated as a backstop in the CORE
  trade path (local and shared pair mutation alike), not a
  separate order book - the pool model and cross-server pair
  discipline are untouched. The reserve is seeded ONLY from a
  routed share of the trade spread
  (`stock-market.market-sim.maker-reserve-spread-share-percent`,
  DESIGN DEFAULT 50; the remainder routes HQ treasury/endowment
  exactly as SPEC 26, split exact to the cent) - no mint, ever.
  Quotes: bid/ask around the close at
  `maker-half-spread-percent` (DESIGN DEFAULT 5), widening toward
  double as reserve coverage thins; an empty reserve or a full
  inventory cap quotes bid 0 (honest refusal), no inventory
  quotes ask 0. Sell side: the treasury redeems what it can above
  the redemption floor, the maker buys the remainder at its bid,
  bounded by reserve and `maker-inventory-cap-percent` (DESIGN
  DEFAULT 10% of outstanding) - neither leg can drain the other.
  Buy side: maker inventory fills first (value returns to the
  reserve: principal + bid margin, the maker's profit routed to
  the reserve, never burned), the pool issues the rest. Maker
  inventory sits outside the holder ledger like the self-holding
  (no dividend, board seat or control) but counts in outstanding.
  On delist, inventory consolidates to the CEO and the reserve
  routes HQ/endowment; on disband the reserve routes out before
  the registry entry dies. Reserve/inventory persist on the
  listing (local YAML + shared codec; absent/malformed on old
  records degrades to 0).
- **Earnings reports:** every
  `stock-market.market-sim.earnings-report-period-days` closes
  (DESIGN DEFAULT 7; <= 0 disables) the close publishes the
  earnings line + maker line through the announce seam: revenue
  proxy (avg daily operating result over the earnings ring),
  treasury, dividend payout ratio, price, sentiment + headline,
  citizen stake and top company holders. `/company market
  earnings <company>` and the market page's "Earnings & market
  maker" tile print the same lines on demand (GUI/text parity).
- **News/sentiment:** `applyMarketSentiment` adds a bounded delta
  (hard clamp `sentiment-cap`, DESIGN DEFAULT +/-0.25), records
  the headline (sanitized, 120 chars), announces it, persists on
  the listing with shared sync, and refuses in degraded mode like
  other book state. Sentiment nudges the indicative and close
  price by (1 + sentiment) inside the cap, still bounded by the
  audit C-7 redemption sanity cap, and decays
  `sentiment-decay-percent` (DESIGN DEFAULT 50) at every close
  (headline clears as it reaches zero). Fundamentals still
  anchor: machines and citizens price settled book value
  (19.9/19.11, `referenceValue`), so a sentiment pump has no
  machine exit - manipulation resistance is preserved.
- **Uniform dividend tax:** withholding at the climate `taxRate`
  of the listing's HQ government (fascist .10, most .05,
  oligarchy .01, anarchist/warband/wilderness 0), the SAME rate
  for every holder - player, company, faction, citizen. The
  treasury withdraws the gross, the holder lands the net
  (net + withheld = gross exact to the cent), withheld sums route
  to the HQ faction treasury else the endowment fund (failed
  deposit queues there, SPEC 26), and the announcement names net,
  withheld, rate and recipient. Order: withholding first,
  garnishment (18.6) reads the net that landed. A refused or
  unwritten leg (citizen purse, payout intent) withdraws and
  withholds nothing.
- **Readouts name NPC holders:** the citizen stake line (19.15)
  is joined by a top-company-holders line (NPC companies marked)
  in text market info, the GUI market page head, and the earnings
  line.
- **Limits (named):** the maker is a backstop, not an order book
  - no limit orders, no intraday repricing, quotes are around the
  published close only; a young listing with no spread history has
  an empty reserve and no bid until trades seed it; sentiment is
  applied by callers (NPCs news), Companies only bounds/decays it.

## 32. Market-sim wave B: shorts/margin, bonds, index funds (Companies 1.3.30, 2026-12-11)

Tyler's order: "add it" for wave B of the market-simulation list
(wave A was SPEC 31; wave C - options, commodity futures, proxy
fights, bank runs/panics + bailout - is NOT built in 1.3.30). All
of it: money routed exact to the cent, uniform tax, NPC and player
same rules, no mint, no leverage creation. NPC citizen/company
policy lives in ArgutusNPCs; this section is the Companies side:
the core, the books, the API. All numbers are DESIGN DEFAULTS
under `stock-market.wave-b.*`, none Tyler-locked. State rides the
listing record (shorts on the shorted listing, bond
issues/holdings/offers on the issuer's record - a faction issuer's
book is a record keyed by the faction id, the index fund's book by
a fixed fund id) so local YAML and the shared codec carry it with
the existing spine discipline; absent/malformed fields on old
records degrade to empty books. Degraded mode refuses wave B
writes like other book state.

- **Public API on MarketManager** (NPCs reflective-optional,
  exact signatures): `citizenShort(UUID,UUID,int) -> String`,
  `citizenCover(UUID,UUID,int) -> String`,
  `citizenShortShares(UUID,UUID) -> int`,
  `companyShort(UUID,UUID,int) -> String`,
  `companyCover(UUID,UUID,int) -> String`,
  `bondLine(UUID) -> String` (best live bond, or "none"),
  `citizenBuyBond(UUID,UUID,double) -> String`,
  `citizenBondValue(UUID) -> double`,
  `companyBuyBond(UUID,UUID,double) -> String`,
  `indexUnitPrice() -> double`,
  `citizenBuyIndex(UUID,double) -> String`,
  `citizenSellIndex(UUID,double) -> String`,
  `citizenIndexValue(UUID) -> double`,
  `companyBuyIndex(UUID,double) -> String`,
  `companySellIndex(UUID,double) -> String`,
  `marketWaveBLine() -> String` (index level, total short
  interest, bonds outstanding/defaulted). String returns are
  null = success, house style. Bond/index amounts are money
  budgets: the exact cost of what fills is drawn.
- **Short selling + margin:** any holder (player/citizen/company/
  faction, the existing holder model; a company cannot short
  itself) borrows real shares - maker inventory first, then pool
  shares issued against the collateral - and sells them into the
  treasury redemption at the close price minus spread, exactly
  like a sell: the redemption floor binds, so a short cannot drain
  a treasury below it, and the spread splits reserve/HQ like every
  trade. Sale proceeds plus initial margin
  (`short-initial-margin-percent`, DESIGN DEFAULT 50; citizen
  collateral drawn through the citizen purse seam like
  `citizenBuy`) sit in an escrow ledger on the listing. Lent
  shares count in outstanding and earn no dividend, board seat or
  control. Caps: total short interest
  (`short-interest-cap-percent`, DESIGN DEFAULT 20% of
  outstanding), per-holder (`short-per-holder-cap-percent`,
  DESIGN DEFAULT 10%), plus the daily trade cap. At every close a
  borrow fee (`short-borrow-fee-percent-per-day`, DESIGN DEFAULT
  0.10% of position value) is drawn from escrow: uniform
  withholding at the HQ climate rate routes HQ/endowment like
  dividends, the net fee lands in the maker/lending reserve.
  Equity below the initial requirement at a close is a margin
  call (announced; `margin add|withdraw` moves collateral);
  equity below maintenance (`short-maintenance-margin-percent`,
  DESIGN DEFAULT 25) force-liquidates at the close. Cover buys
  the shares back from the treasury at close plus spread out of
  escrow, returns them to their lender source (maker/pool),
  withholds the uniform HQ climate tax on a realised gain
  (proceeds - cover value - borrow fees paid), and lands the
  remainder exact to the cent; a voluntary cover the escrow
  cannot fund refuses, a forced cover underwater is capped at the
  escrow - losses stop at collateral+proceeds, nothing is minted
  to make the treasury whole. Delisting is blocked while shares
  are lent out; disband force-covers and sweeps settlement money
  to the CEO; a dead citizen's short force-covers for their heir
  (else HQ/endowment) at the close estate settlement.
- **Bond market:** companies AND factions issue bonds (face,
  coupon per period, term in closes; issuer credit = book net
  worth for a company, treasury for a faction). Explicit issuance
  (CEO / faction Officer+, GUI tile at default terms, text with
  custom terms) creates unsold inventory; buys draw inventory
  first, then extend the best issue, and auto-issue at a
  credit-priced coupon (base + leverage spread, clamped to the
  configured band) when no live issue exists - so NPC
  companies/factions issue on the same road with no separate
  policy seam. Committed face is capped at
  `bond-cap-percent-of-net-worth` (DESIGN DEFAULT 50) with a
  minimum net worth; an issuer in a missed-payment grace sells no
  new paper. Price per face is par adjusted by the coupon's edge
  over base across periods remaining, less a missed penalty;
  defaulted/redeemed paper prices at 0. Sale proceeds land in the
  issuer treasury exact. Paper is tradable between holders:
  escrowed offers at an asking price, accepted by a buyer who
  pays the seller exact (offered face still earns its seller the
  coupon). Coupons pay from the issuer treasury every
  `bond-coupon-period-days` closes (DESIGN DEFAULT 7) pro-rata
  exact to the cent with uniform withholding at the issuer's
  climate rate (HQ government for a company, the faction's own
  government for a faction); maturity redeems face plus final
  coupon. A payment the treasury cannot fund is MISSED (announced,
  bounded sentiment hit on a listed issuer via the SPEC 31 seam),
  grace `bond-grace-days` closes (DESIGN DEFAULT 3) to cure, then
  DEFAULT: the issuer treasury is swept pro-rata to holders
  (withholding on the coupon fraction), the issue is marked
  defaulted with its recovery recorded, the shortfall is written
  down, and a larger sentiment hit lands. No leg mints. Disband
  defaults a company's bonds with the sweep; a dead citizen's
  face passes to their heir, else back to issuer inventory.
- **Index funds:** a realm index over listed companies,
  cap-weighted by reference (settled-book) value times shares
  outstanding. The fund is a FUND holder whose money rail is its
  cash-reserve ledger; it holds ACTUAL shares bought pro-rata
  through the core trade path (close price, spread routed, daily
  cap, maker inventory first, Collective cap binds it like a
  private holder) - no synthetic mint. Unit price = NAV (cash
  reserve + shares at close) over units outstanding, initial
  `index-initial-unit-price` (DESIGN DEFAULT 100). Any holder
  including citizens buys/redeems units for a money amount;
  redemption sells constituent shares pro-rata through the core
  path and pays only cash actually raised (partial redemption
  burns only the units paid for). The management fee
  (`index-management-fee-percent`, DESIGN DEFAULT 0.5) on
  buy/redeem routes to the largest constituent's HQ
  jurisdiction/endowment. Excess reserve above
  `index-cash-reserve-percent` (DESIGN DEFAULT 5% of NAV) invests
  at buys and at every close. Fund shares earn dividends into the
  reserve (withheld like every holder) but the fund is never a
  controller, board seat or directing mind; a squeeze-out pays
  the fund like any minority. A dead citizen's units pass to
  their heir, else escheat to the fund.
- **Surfaces:** `/company market short|cover|margin|bond|index`
  with quote-and-confirm on money-moving legs, GUI tiles on the
  market page (index buy/redeem, wave B readout) and the company
  page (short, cover, bond buy, shorts/margin/bonds readout, CEO
  bond issue; bond desk also on unlisted issuers' pages), and
  wave B lines in market list/info/portfolio. Announcements name
  amounts and recipients.
- **Limits (named):** wave B writes publish through the listing
  merge like sentiment/poison-pill state, not the trade pair
  journal - simultaneous wave B writes to the same book on both
  servers resolve by merge, not by pair atomicity; a citizen
  payout whose purse rail cannot land it (dead/departed, or homed
  on the peer with no intent route for that leg) routes to the
  jurisdiction/endowment rather than waiting in an intent; a CEO
  may short their own company personally (the holder model treats
  the person and the company as different holders everywhere);
  faction bond offers are accepted by naming an online seller
  player, so company/faction-held offers settle through the same
  text leg only when the seller key is a player's.

## 33. Market-sim wave C: options, futures, proxy fights, bank runs (Companies 1.3.31, 2026-12-11)

Tyler's order: "add it" for wave C, the final wave of the
market-simulation list (wave A SPEC 31, wave B SPEC 32). All of
it: money routed exact to the cent, uniform tax, NPC and player
same rules, no mint. NPC citizen/company policy lives in
ArgutusNPCs; this section is the Companies side: the core, the
books, the API. All numbers are DESIGN DEFAULTS under
`stock-market.wave-c.*`, none Tyler-locked. State rides the
listing record (options and the proxy fight on the target
listing, bank confidence/crisis on the bank company's record,
futures contracts and commodity spot prices on a fixed futures
book record) so local YAML and the shared codec carry it with
the existing spine discipline; absent/malformed fields on old
records degrade to empty books/default confidence. Degraded mode
refuses wave C writes like other book state.

- **Public API on MarketManager** (NPCs reflective-optional,
  exact signatures, String = error or null):
  `citizenBuyOption(UUID,UUID,boolean,int) -> String`,
  `companyBuyOption(UUID,UUID,boolean,int) -> String`,
  `citizenOptionValue(UUID) -> double`,
  `citizenOpenFuture(UUID,String,boolean,int) -> String`,
  `companyOpenFuture(UUID,String,boolean,int) -> String`,
  `citizenFutureValue(UUID) -> double`,
  `proxyLine(UUID) -> String`,
  `citizenProxyVote(UUID,UUID,boolean) -> String`,
  `bankRunLine(UUID) -> String`,
  `citizenPanicWithdraw(UUID) -> String`,
  `marketWaveCLine(UUID) -> String`.
- **Options:** calls/puts on listed companies, one contract =
  `option-shares-per-contract` shares (DESIGN DEFAULT 10), strike
  at the close price when written, term `option-term-days`
  closes (DESIGN DEFAULT 14). Premium is priced off volatility:
  realised volatility is the standard deviation of per-close log
  returns over the price history (floored/capped), and the
  premium is notional x (base percent + volatility x factor x
  sqrt(term/30) + |sentiment| x sentiment factor) - deterministic
  pure math, news raises the premium either way. A writer posts
  escrow collateral (`option-collateral-percent`, DESIGN DEFAULT
  50% of strike notional) drawn exact before the contract can
  sell; holder-written offers are matched oldest-first (split
  when larger than the buy) and the underlying company
  auto-writes the remainder from its treasury like bond
  auto-issue, capped at `option-writer-treasury-cap-percent` of
  treasury and the redemption floor. The buyer premium splits
  uniform withholding at the HQ climate rate (routed HQ
  treasury/endowment) and writer net exact; a leg that cannot
  land routes/refunds, never burns. Expiry cash-settles intrinsic
  exact from escrow - the writer's loss is capped at the escrow -
  and the remainder returns to the writer; unsold offers return
  escrow whole; writers may cancel unsold offers. Delisting is
  blocked with open options or a live proxy fight; disband
  cash-settles at the last close; a dead citizen's option passes
  to their heir, else settles at the close estate step.
- **Commodity futures:** wheat/iron/gold spot indices with base
  prices, moving each close deterministically: mean reversion to
  base, a wheat harvest sine cycle, war pressure (the share of
  listed companies in debt or carrying missed/defaulted paper -
  the realm stress the books record) lifting iron/gold/wheat,
  and average listed sentiment; per-close move clamped, spot
  floored at a tenth of base. Long/short contracts
  (`future-units-per-contract` units, DESIGN DEFAULT 10) post
  both-side margin (`future-margin-percent`, DESIGN DEFAULT 25%
  of entry notional) into the cohort pool; hedging and
  speculation are the same contract on the same rules. Expiry
  cash-settles exact against spot, zero-sum from the pool:
  losers forfeit up to their margin, winners claim pro-rata when
  the pool is short (an unmatched directional book has no
  counterparty to mint from - named limit), uniform tax on a
  realised gain at the largest constituent's HQ climate rate
  routed like the index fee, remaining margin returns exact.
  No early close (the pool settles as a cohort). A dead
  citizen's future passes to their heir, else its escrowed
  margin routes to the largest constituent's HQ/endowment.
- **Hostile takeover depth - proxy fights:** an accumulator at
  `proxy-threshold-percent` of outstanding (DESIGN DEFAULT 15%)
  opens a fight naming an appointee - manually through the
  player doors, or automatically at the close when the largest
  non-controller accumulator crosses the threshold (citizens and
  the fund vote but never lead). Shareholders vote
  share-weighted (weight = shares at tally; citizens included,
  self-holding and fund excluded) over `proxy-window-closes`
  closes (DESIGN DEFAULT 7); success needs support over
  opposition AND `proxy-quorum-percent` of outstanding (DESIGN
  DEFAULT 25), then transfers control through the existing
  seams: a company raider becomes parent (merger seam) and a
  named free appointee is installed CEO through the
  shareholder-vote seam (golden share still vetoes), announced
  with press/sentiment interlock. Incumbent defenses: buyback
  through the core trade path into the self-holding, poison
  pill through the section 23 seam, and a white knight who
  declares, is recorded, and casts its shares oppose (further
  accumulation through the ordinary buy path - no treasury is
  conscripted). Cooldown between fights; announcements name
  raider, tally and outcome.
- **Bank runs/panics:** a confidence metric per banking company
  (stored on its record; any company reads a confidence target,
  a faction id reads treasury confidence - factions hold no
  deposit ledger here, named limit). Confidence targets reserve
  cover (liquid treasury over deposits) with sentiment, debt,
  freeze and missed/defaulted paper (own bonds + defaulted loans
  owed to the bank) dragging; it falls fast and rises slow per
  close, and bad news through the sentiment seam hits it
  immediately. Below `bank-panic-confidence-threshold` (DESIGN
  DEFAULT 0.35) with deposits outstanding is a bank run:
  liquidity-crisis state, the existing freeze engages, and
  depositor withdrawals (player panic door, citizen panic API)
  pay where liquid and queue in request order against liquidity
  where not. After `bank-crisis-grace-closes` (DESIGN DEFAULT
  3) the crisis resolves: a bailout from the guarantee/HQ/owner
  faction treasury covering the full shortfall exact (routed,
  announced, confidence restored, freeze lifted once the queue
  is covered; faction leadership may also bail out manually),
  or collapse - remaining assets (liquid treasury + endowment)
  swept and distributed to depositors pro-rata exact to the
  cent, accounts and queue closed, shortfall written down,
  sentiment/press interlock. A disbanding bank with deposits
  collapses the same way before other settlement legs.
- **Surfaces:** `/company market option|future|proxy|bank` with
  quote-and-confirm on money-moving legs, GUI tiles on the
  market page (futures desk, wave C readout) and the company
  page (buy call/put, write options, proxy desk, options/proxy/
  bank readout, panic withdrawal, bailout), and wave C lines in
  market list/info/portfolio. Announcements name amounts and
  recipients.
- **Limits (named):** wave C writes publish through the listing
  merge like wave B state, not a trade pair journal -
  simultaneous wave C writes to the same book on both servers
  resolve by merge, not pair atomicity; futures winners are
  capped at what the opposing side actually posted (zero-sum
  pool, no clearinghouse mint) and there is no early futures
  close; a citizen payout whose purse rail cannot land it
  routes to the jurisdiction/endowment (or the Vault rail for
  collapse distributions) rather than waiting in an intent;
  faction banks have no deposit ledger in Companies, so
  `bankRunLine` on a faction is a confidence readout with no
  depositor queue; a dead citizen's bank deposits are not
  estate-settled by wave C (they pay/queue/collapse on the
  ordinary rails).
