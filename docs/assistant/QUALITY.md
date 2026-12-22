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
- The till-only CASHIER role cannot call `/api/assistant/**` at all (V84 decision; the web hides the button).
- Live business data is sent to a model only for workspaces in `app.assistant.live-tenants`, with zero-price,
  no-data-collection, zero-data-retention routing. Reports and their PDF are deterministic.
