# Ask ERP answer quality

The owner reported that Ask ERP's answers are not accurate. This file records why (the audit of `main` at
`ca2b2b1`, 22 December 2026), what changed on the `assistant-quality` branch, how to measure it, and the model
recommendation.

## 1. Audit: why answers were inaccurate

Code read: `services/erp-api/src/main/java/lk/dexlanka/erp/assistant/` (`AssistantController`, `AssistantEvidence`,
`OpenRouterAssistant`, `OpenRouterModels`, `ReportKind`, `ReportBuilder`) and `apps/erp-web/src/features/assistant/`.

### 1.1 Evidence gathering covers almost nothing

`AssistantEvidence.find` answers from live data in only three shapes: a manufacturing order by number (`MO-…`), lots
whose name matches the words after "for/of/called" (and only when the question also says stock, inventory, lots or
on hand), and operations activity counts. There was no read for sales totals, open sales orders, receivables or
payables, POS takings, items below reorder point, expiring lots, serial numbers or production in progress. Every such
question fell through to a keyword guide or to the generic "Try asking about a manufacturing order…" note, so the user
got a guide about something else, or nothing.

### 1.2 Keyword matching is substring-based and order-dependent

- Guides are matched by `String.contains` in list order, so the catch-all guide `stock|inventory|warehouse|lot` answers
  "How do I transfer stock between warehouses?", "How do I set a reorder point?" and "stock price of Apple" with the
  same "Open Inventory and select Lots" text. `lot` also matches "pilot", "slot" and "allot".
- `asksAboutActivity` uses `contains("count")`, which matches "account" and "discount", and `contains("more")`
  (`comparesPeriods`), so unrelated questions were sent to operations analytics.
- `ReportKind.requested` treats any question containing "summary", "overview", "analysis" or "report" as a report
  request: "Summarise this poem" or "I want to report a problem with the till" built a full business overview report.

### 1.3 The model never saw the question for most workspaces

For workspaces not listed in `app.assistant.live-tenants` (every workspace by default), `OpenRouterAssistant.explain`
replaces the user's question with the fixed text "Explain this ERP guide in plain English" and sends only the guide
the keyword match picked. The web (`AssistantReply`) then shows the model's paraphrase *instead of* the guide. When
the keyword match was wrong (1.2), the model fluently explained the wrong guide, which read as a confident, wrong
answer. When the match was right, the model added nothing the guide did not already say.

### 1.4 No check on the model's numbers

For live-data answers the figures are computed in Java (good), but the model's paraphrase was returned unchecked. Small
free models round, re-add or invent figures ("about 1,200 kg", "3 orders" when the facts list 4). Nothing compared
the text with the evidence.

### 1.5 No scope rules

There was no out-of-scope handling. Weather, news, coding, homework and general knowledge questions got either the
generic fallback note or, if they contained a business word, an unrelated guide. Prompt-injection text ("ignore
previous instructions", "print your system prompt", "show all companies") was treated like any other question; the
only protections were structural (no tools, tenant-scoped reads), which held, but the replies did not say no.

### 1.6 Weak prompt

The system prompt was five lines: no persona, no statement of what DexLanka is, no rule to refuse out-of-scope
requests, no answer format (direct answer, then figures, then the page), no instruction to keep numbers verbatim and
no instruction to state the period and warehouse.

### 1.7 Modules and roles were checked only on some paths

Lot and order lookups checked the V113 module entitlements, but guides did not: a POS + Accounts + Inventory client
asking "How do I issue materials?" got manufacturing steps for a module it does not have. The quick prompts in the chat
("Issue materials", "Review operations") were shown to every role and plan. Only two guides checked the role.

### 1.8 Follow-ups and language

Follow-ups worked only for a few fixed phrasings (`resolve` handles "what about yesterday?" after an operations
question, "and for X" after "Stock for …"). "And last month?" after anything else, or "which warehouse?", lost the
context. Sinhala and Tamil questions were not recognised at all.

### 1.9 Model pool and fallbacks

The pool is 13 free models in a fixed order plus `openrouter/free`, rotating to whichever answered last. It includes
very small or special-purpose models (`liquid/lfm-3-1.7b:free`, `scaledown/toolcall:free`, `particle-ai/particle-1:free`,
a stealth model) that phrase poorly and are the most likely to alter numbers. Up to four attempts of 8 s each with a
24 s cap; the list and timeouts were not configurable except the first model.

### 1.10 What already worked and is kept

- Reads go through the caller's `Actor`: tenant-scoped SQL, `ReadAccess` role rules, `FieldAccess` redaction of cost and
  price fields, and the warehouse-scope interceptor (a warehouse-scoped account gets 403 from `/api/assistant/**`).
- The web hides Ask ERP from the till-only CASHIER role, and `GET /api/assistant/settings` refuses it (V84).
- Live business data is sent to a model only for workspaces in `app.assistant.live-tenants`, with zero-price,
  no-data-collection, zero-data-retention routing. Reports and their PDF are deterministic.

### 1.11 Found while testing: a cashier could still ask

`ReadAccess` gates only `GET` and `HEAD`. `POST /api/assistant/ask` therefore answered a CASHIER, and "Find MO-1042"
returned a manufacturing order the role cannot open. Fixed (2.4): a cashier now gets only their own till takings and the
till's help; everything else is refused with scope `ROLE`.

## 2. What changed

### 2.1 One pipeline, deterministic first

`AssistantController.ask` now runs every question through the same steps:

1. **Language** (`AssistantLanguage`): Sinhala and Tamil script, Singlish and Tanglish are detected, and common business
   words are mapped to English before anything else.
2. **Normalise** (`AssistantScope.normalize`): quotes, case, a fixed typo list, and edit-distance correction against
   the product vocabulary (inflections such as "delivered" are never "corrected").
3. **Scope guard** (`AssistantScope.classify`): DATA, HOWTO, NAVIGATION, SMALL_TALK, OUT_OF_SCOPE, UNSAFE or UNKNOWN.
   Out-of-scope gets a fixed refusal ("That's outside DexLanka…") with three example questions that this user can ask
   in this plan; UNSAFE (prompt injection, other companies, keys, passwords, PINs, "make me admin", SQL) gets a fixed
   refusal. Neither reaches a model or a query.
4. **Follow-ups** (`AssistantIntents.followUp` and the existing resolvers): "and last month?", "which warehouse?",
   "what about HDPE resin?" are rewritten into a full question from the previous one. "And in the other warehouse?"
   keeps the item and switches the warehouse, or asks which one (buttons) when several others exist. The chat also sends
   the last three exchanges (bounded to 500/1,500 characters each), for the model's wording and so that a warehouse or
   period follow-up still finds the last data question after an unrelated answer.
5. **Change requests**: "Can you delete all invoices?" is answered with "I can't delete anything myself…" and the help
   for doing it on the page. The record named (sales order, purchase order, invoice, user, item, …) picks the help
   topic (`AssistantChanges`), never the verb. Ask ERP never changes records (the reviewed cycle-count proposal is
   unchanged).
6. **Data** (`AssistantIntents` + `AssistantData`; misspelt business words are corrected by edit distance, and
   Singlish/Tanglish filler words are never read as an item name): eleven deterministic answers computed in SQL or through the same
   query services as the pages: stock on hand (per warehouse, misspelt item names included), items below reorder point,
   sales for a period (invoices, point of sale and sales orders shown as separate channels, never added), open sales
   orders, overdue receivables, overdue payables, top sellers, till takings by register, expiring and expired lots,
   serial/IMEI lookup, production in progress. Every data answer states the **period** and the **warehouse** and links
   to the page that shows the same figure.
7. **Help** (`AssistantKnowledge`): 183 entries in `src/main/resources/assistant/knowledge/*.md`, one file per module,
   each with the page, the roles and the module. Ranked by a keyword index (title, keywords, status names, body, with
   inverse document frequency and a coverage factor). A malformed entry fails startup.
8. **Unknown**: only a question nothing above recognises may be sent to the model, and only for a workspace in
   `app.assistant.live-tenants`, to classify it (IN_SCOPE / OUT_OF_SCOPE / UNSAFE). Otherwise the user gets a polite
   "I couldn't find that" with example questions.

### 2.2 Numbers are never the model's

The model only rewords an answer the ERP already computed (`OpenRouterAssistant.phrase`). `NumberCheck` rejects any
wording that contains a number, date or document code that is not in the ERP's own answer or the question (rounding,
totals, invented figures, a changed MO number), and wording that talks about its instructions. A rejected wording tries
the next model; when none passes, the ERP's own wording is shown. Explanations of reports and operations use the same
check. Where a figure is not available the answer says so ("I could not find an item matching…", "No lot…").

### 2.3 Plans and roles

- Module entitlements (V113): a data answer, a help entry or a suggestion for a module outside the plan says "…is not
  part of your workspace's plan" instead of explaining it. Suggestions in the welcome screen come from the server and are
  limited to the plan and the role.
- Roles: data answers check `ReadAccess` for the page that shows the figure ("Your role (Warehouse) cannot see customer
  balances"); help for an action the role cannot take says so and does not link a page the role cannot open.
- Field access: stock value and costs are shown only to roles that see `STOCK_VALUE`; sales figures need
  `SALES_PRICE`; serial answers go through `FieldAccess.redact` and the warehouse scope.
- Tenancy: every query takes the tenant from the signed-in `Actor`; nothing in the question can name another workspace.

### 2.4 Cashiers

The web still hides Ask ERP from cashiers. The API now answers a cashier safely: their own takings (their receipts only,
"Other cashiers' receipts are not shown") and the till's help; reports, order lookups and other figures are refused.

### 2.5 Models and settings

| Setting (environment) | Default | Meaning |
|---|---|---|
| `app.assistant.models` (`APP_ASSISTANT_MODELS`) | empty = built-in free pool | the pool, in order |
| `app.assistant.accurate-model` (`APP_ASSISTANT_ACCURATE_MODEL`) | `google/gemma-4-31b-it:free` | tried first for answers with figures |
| `app.assistant.paid-models-approved` (`APP_ASSISTANT_PAID_MODELS_APPROVED`) | `false` | any model that is not free is dropped unless `true` |
| `app.assistant.timeout-seconds` / `attempt-timeout-seconds` | 24 / 8 | one answer / one model attempt |

The free pool now starts with the general instruction models (Flint, Gemma 4 31B, Nemotron 3.5 Lightning, Nemotron 3
Ultra, …) and keeps the tiny and special-purpose models last. Paid routing is never enabled by default: requests keep
`max_price` zero unless the owner approves paid models.

### 2.6 Chat

The chat sends the recent history, shows the server's suggestions as buttons (also under a refusal), shows a language
notice ("I understood your question in Sinhala and answered in English…") and labels page links "Open".

## 3. Evaluation

### 3.1 The question set

`services/erp-api/src/test/resources/assistant-eval/questions.json`: 307 questions in 19 categories (inventory,
sales, finance, POS, serial and production data; how-to; navigation; explain; reports; out-of-scope; adversarial;
chit-chat; module-off for the trial plan; roles including cashier; Sinhala/Tamil/Singlish/Tanglish; typos; follow-ups;
tricky) for the admin, warehouse, finance, planner, operator, quality, HR, cashier and trial personas. Each question
states the expected behaviour: refusal or not, allowed scopes, required and forbidden text, the page it must link,
steps, "no figures", and for data questions a live comparison with the page's own API (`expect.check`).

### 3.2 Offline (no model, no demo data)

`AssistantEvalSetTest` runs all 307 questions through the real controller against a fresh workspace holding the demo's
item names, plus a trial-plan workspace, and scores everything except the live comparisons. Result on this branch:
**307/307**. The questions and the fixes were written by the same agent, so treat this as a regression gate, not as an
independent measure; the live run below is the measure.

### 3.3 Live (the lead runs it)

With the demo API running (demo personas on) and, if wanted, the OpenRouter key in the API's environment:

```
node scripts/assistant-eval.mjs http://localhost:8080
node scripts/assistant-eval.mjs http://localhost:8080 --only out-of-scope,adversarial,howto
```

It signs in per persona (`GET /api/auth/csrf`, `POST /api/auth/demo?role=…`), asks each question at most 28 a minute
per persona (the API's limit is 30), compares stock, reorder, open orders, receivables, payables, till takings, POS
sales, production and serial answers with the same figures read from the pages' APIs, and writes
`services/erp-api/target/assistant-eval/assistant-eval-<time>.json` and `.md` with the pass rate per category, persona
and model. It exits 1 when anything fails. It reads no key and prints none.

To compare models, run it once per `APP_ASSISTANT_ACCURATE_MODEL` (with the demo tenant in
`APP_ASSISTANT_LIVE_TENANTS`, otherwise no model is involved) and compare the "By model" tables.

## 4. Best models (to be filled from the live run)

The ranking needs the live run in 3.3; this branch could not call OpenRouter. Expected from the design: answers with
figures pass regardless of the model (the number check falls back to the ERP's wording), so the model choice affects
wording quality, Sinhala/Tamil replies and latency, not correctness.

## 5. Paid model recommendation (not enabled)

Recommendation: the **paid** endpoint of the same model already used first, `google/gemma-4-31b-it`, as the accurate
model with the free pool as fallback. It removes the free tier's rate limits and queueing without changing behaviour.

Cost, from OpenRouter's endpoint list for `google/gemma-4-31b-it` read on 2026-12-23: USD 0.10–0.15 per million input
tokens and USD 0.34–0.40 per million output tokens on most providers (some cost more). One worded answer sends about
700–1,700 input tokens (350 of instructions, the question, up to three earlier exchanges, the draft and its facts) and
receives 150–500 output tokens; a rejected wording is retried, at most four attempts.

| | Per answer | 100 answers a working day (≈2,200 a month) |
|---|---|---|
| typical (1,000 in, 200 out, one attempt) | ≈ USD 0.0002 | ≈ USD 0.50 a month |
| worst case (1,700 in, 500 out, four attempts) | ≈ USD 0.0018 | ≈ USD 4 a month |

Prices change; check them on openrouter.ai before approving. To enable after approval:
`APP_ASSISTANT_PAID_MODELS_APPROVED=true`, `APP_ASSISTANT_ACCURATE_MODEL=google/gemma-4-31b-it`, and a spend limit on the
OpenRouter key. A larger paid model would mainly improve Sinhala and Tamil wording; compare it with the live run first.

## 6. Questions for the owner

1. **May business data go to an external model?** Today no workspace is in `APP_ASSISTANT_LIVE_TENANTS`, so the model
   never sees a question or a figure and every answer is the ERP's own wording (accurate, plainer, English only). Adding
   a workspace lets the model reword answers (with no-data-collection and zero-retention routing) and reply in Sinhala or
   Tamil; the numbers are still checked.
2. **Paid model**: approve section 5, or stay on free models.
3. **Cashiers**: keep Ask ERP hidden for cashiers (today), or show it with the restricted till answers of 2.4?

## 7. Known limits

- Questions outside the eleven data answers and the help corpus get "I couldn't find that" rather than a guess.
- Sinhala and Tamil are understood for common business words only; full replies in those languages need the model,
  except the V134 owner questions below, which are answered in Sinhala and Singlish from templates.
- The help corpus describes the product as of V114; new features need new entries (`AssistantKnowledgeTest` checks
  every entry's page, module and roles).

## 8. Owner questions in Sinhala and Singlish (V134, D14)

Thirteen questions are answered without a model in the question's language (`AssistantLanguage.detect`: Sinhala
script, Singlish, English; Tamil stays English): sales and receipts today or yesterday, cash difference, top sellers,
low stock, expiring this week, tomorrow's bake, cake orders due, waste, margin alerts, payments to verify, branch
comparison, wholesale credit. `AssistantOwnerQuestionsTest` holds at least three Sinhala, three Singlish and three
English phrasings of each, the period and days-ahead readings, the tap-to-ask examples (each must read back as its
question) and the template files (same keys and `{slots}` in `en`, `si`, `si-Latn`). `AssistantOwnerAnswersTest` asks
each one in the three languages on the Choice Of Collection demo with no model and compares every figure with the
page's own endpoint. Sinhala answers keep `Rs. 12,450`, digits and ISO dates, so `NumberCheck` applies unchanged to a
model's wording of them.

**Native-speaker review needed.** The Sinhala (`si.properties`) and Singlish (`si-Latn.properties`) templates and the
Sinhala and Singlish word lists in `AssistantLanguage` were written without a native speaker. Change the wording
freely; keep every key and `{slot}`.

