# ArgutusCompanies — Architecture

A map for agents and humans arriving cold. Behaviour lives in
`SPEC.md` (locked); this file says WHERE it lives in code. Two build
trees carry identical sources except `plugin.yml`'s version line:
`plugin-vanilla-build/` (Paper 26.3, JDK 25) and
`plugin-hybrid-1.21.1/` (MC 1.21.1 / Youer, JDK 21).

## Entry points

- `ArgutusCompanies` (plugin main) — wires everything in `onEnable`:
  Vault check, the three managers + stores, hooks, listeners, the
  GUI (`Menus` + `Prompts`), the `/company` + `/co` command, and a
  1-minute repeating task (`minuteTick`) that drives every daily
  cycle. Accessors `manager()`, `bank()`, `market()` are also the
  reflective front door other plugins use.
- `command/CompanyCommand` — the text leg of every surface (§16
  parity: same manager calls as the GUI, never its own rules).
- `gui/Menus` — every screen; renders into inventories held by
  `gui/MenuHolder` (screen state: screen id, pages, subject ids,
  parent for exact Back). `gui/Prompts` — the chat-capture pattern:
  a visible, expiring armed state; cancel/expiry/quit always return
  the player to the menu that armed it.
- `listener/` — `ProtectionListener` (claim/storage protection),
  `DeliveryChestListener` (deposit-only contract delivery chests),
  `WorkListener` (industry work), `PerksListener` (membership perks).

## Managers (all state changes live here; GUI/command are doors)

- `CompanyManager` — companies, membership, land claims + tenancy,
  contracts board, espionage, state actions; the daily upkeep
  (`runUpkeep`) and payday (`runPayday`) cycles. SPEC §1–§17.
- `BankManager` — loans, applications, deposits, credit ledger,
  garnishment, bank freezes; the daily service cycle
  (`runDailyService` → `serviceLoan` → `declareDefault`). SPEC §18.
- `MarketManager` — listings, trades, dividends, control/squeeze,
  the NPC machine + Director steps, and the daily close
  (`runClose`: estate settlement → closes → dividends → reprice →
  machine step). SPEC §19.

## Pure logic (`logic/` — no Bukkit, unit-pinned)

`BankMath`, `MarketMath` (incl. the `Holder` share-holder record —
NOT the GUI's `MenuHolder`), `ContractMath`, `UpkeepMath`,
`VoteMath`, `ExchangeMath`, `EspionageMath`, `DeliveryChestMath`,
`MemberRecords` (offline member resolution for the text leg),
`ClimateTable` (per-government climate: subsidy/tribute/tax…),
`Industries`, `TierMath`. If a rule can be stated without a server,
it lives here and a test pins it.

## Models & state

- `model/` — `Company`, `Contract`, `Loan`, `LoanApplication`,
  `CreditEntry`, `DepositAccount`, `MarketListing`, `Role`.
  Plain records/classes with accessors; managers own mutation.
- `store/` — one YAML file per store, saved via tmp-file swap:
  `CompanyStore` → `companies.yml` (companies, moles, scheduler
  stamps) + `contracts.yml` (the board); `BankStore` →
  `banking.yml` (loans, applications, deposit accounts, credit);
  `MarketStore` → `market.yml` (listings + holder ledger).
  Persisted keys are a frozen surface — never rename them.
- Config: `config.yml` via `plugin.getConfig()`; both managers'
  `cfg()` methods rebuild a typed config record from it per call —
  hot paths snapshot it once per pass (1.3.13).

## Seams (reflective, house hook pattern — names are load-bearing)

- Outbound, in `hook/`: `FactionsHook` (territory owner, faction
  government, byId), `CoreHook` (job identity), `NpcsHook`
  (citizen purse/receivable/heir probes), `BlueMapHook` (HQ
  markers), `CompanyEvents` (event feed to the MC Bridge).
  A missing plugin degrades the seam, never crashes the caller.
- §71 donations (1.3.14): Companies owns four seams — `BankManager.
  forgiveLoan` (write-off), `CompanyManager.acceptContract(…, boolean)`
  (contract gift-flag; `Contract.giftDeclared`), `CompanyManager.
  stateLevy` (Collective/Technocracy only, `logic/DonationMath`
  gates), and the HQ claim key (`Company.hqClaimKey` /
  `CompanyManager.companyHqClaimKey`). Gifts book OUT through
  `NpcsHook.recordCompanyGift` → NPCs' `recordCompanyGift` record
  seam, resolved separately and fail-soft. See SPEC 1.3.14 note.
- Inbound: ArgutusNPCs consumes `MarketManager`'s citizen-investor
  surface reflectively (§19.15) — `listedCompanyIds`,
  `marketPrice`, `citizenShares`, `citizenBuy` are wired today;
  `citizenSell`, `isListed`, `indicativePrice` are the same
  designed surface (buy/sell parity is in the locked spec) and
  must not be deleted as "unused". NPCs also stamps delivery
  contracts through `Contract.stampDelivery`, resolved by exact
  signature — the `Contract` constructor is frozen for this reason.

## SPEC section → code

§1 company · §2 land · §3 tenancy · §4 pushout · §5 industry ·
§6 contracts · §7 government climate → `CompanyManager` (+
`ClimateTable` for §7's numbers). §8 debt · §9 strikes ·
§10 espionage · §12 perks · §17 nationalization →
`CompanyManager`. §13A/§16 interface law → `gui/` + `command/`
(both legs, one manager). §18 banking → `BankManager` +
`BankMath`. §19 market → `MarketManager` + `MarketMath`.
§19.15 citizen investors → `MarketManager` citizen API +
`hook/NpcsHook`.
