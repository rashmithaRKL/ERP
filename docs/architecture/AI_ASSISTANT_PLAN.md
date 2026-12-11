# In-app ERP assistant plan

Add **Ask ERP** to DexLanka Manufacturing Pro. A signed-in user can ask where to find a feature, how a workflow works, or what their current records show. The assistant answers in simple English, explains unfamiliar terms, and links to the relevant ERP page or record. Roll out the data coverage by module so each answer can be checked against the application.

## What the assistant can answer

| Need | Example | Evidence |
|---|---|---|
| Find a screen or record | “Where do I check stock?” or “Find manufacturing order MO-1042.” | Visible routes, exact document numbers, and the matching product or order |
| Understand a workflow | “What does quarantine mean?” or “How do I issue materials?” | Versioned workflow help with steps and links |
| Explain a status | “Why can’t I start this order?” | Its current status, operations, reservations, or recorded holds, where available |
| Analyze a pattern | “Were there more production postings this week?” | An existing ERP metric or approved calculation with date window, counts, and comparison basis |
| Explain a forecast | “How did the ERP estimate next month’s demand for this item?” | The existing forecast, shipment history, and backtest results for the selected item and horizon |

Keep the first response short. Start with what happened, explain why when the records establish a reason, and suggest one next screen or action. Show the date range and units for numbers. Ask a focused follow-up when an item, site, or period is ambiguous. If the evidence is incomplete, say which part is missing and offer the relevant record.

A fictional answer to an order question might read:

> MO-1042 needs 80 kg of PET resin. The warehouse has issued 60 kg, so 20 kg remains to be issued. Open the order’s **Material snapshot** to see the quantities.

## Fit with the current ERP

The React workspace already has a Help dialog, workspace search, a role-aware route registry, and links into page filters and records. Use those components and conventions for the entry point and sources. Put **Ask ERP** in the signed-in workspace, with an optional prompt from the current page such as “Explain this forecast.” The panel should work by keyboard and fit on a phone. [Workspace shell](../../apps/erp-web/src/app/WorkspaceShell.tsx) · [Workspace search](../../apps/erp-web/src/app/CommandPalette.tsx) · [Route registry](../../apps/erp-web/src/app/routes.tsx)

The Java API and PostgreSQL already own authorization, transactions, and business figures. Manufacturing orders, inventory, operations analytics, and forecasts have dedicated reads. Use their domain queries for evidence and use the existing date, units, and money conventions for calculations. Give each pilot lookup a small response with only the approved fields. [Architecture](ARCHITECTURE.md) · [API contract](../api/API.md)

## Proposed request flow

```mermaid
flowchart LR
    A["Ask ERP panel"] --> B["Spring assistant endpoint"]
    B --> C["Check session and allowed lookups"]
    C --> D["Existing ERP reads and versioned help"]
    C --> E["Configured model adapter"]
    D --> E
    E --> F["Validate answer and attach ERP sources"]
    F --> A
```

1. Add an assistant feature in the existing React app and a small `assistant` package in Spring Boot. A same-origin `POST /api/assistant/ask` accepts a question and an optional page. Later stages can add bounded follow-up context. Use the existing session and CSRF mechanism. Keep the initial request-response contract usable with a fake model. The pilot follows the current subscription and licence guards for POST requests.
2. Resolve the tenant and role from the authenticated server principal. The pilot uses server-selected lookups with typed parameters and fixed limits. The server resolves the scope and runs the approved query. A future model-proposed lookup would go through the same checks. Keep route, module, and field checks per lookup. Controller interceptors run on requests to their original routes, so direct service calls need checks at the assistant boundary.
3. Retrieve a few relevant help sections or records and pass a compact evidence payload to the configured model. Treat record text and retrieved help as data. Run calculations and comparisons in the ERP, then use the model to explain their meaning. Have the server supply trusted links and render important figures directly from the records. Validate sources against the records fetched for the current turn.
4. Return the explanation, relevant ERP links, and the time or period used. Keep built-in Help and ERP search available on the local workspace when AI is disabled, the internet connection drops, or the provider times out. An approved model on the local network can be evaluated for sites that need AI without internet access.

## Data access and operating rules

- **Pilot access.** Start with enabled company workspaces and supported tenant roles. Each lookup enforces role, tenant, module entitlement, and applicable warehouse scope. The platform operator console stays separate. Warehouse-scoped users get live assistant tools once the scoped routes and grants pass dedicated tests.
- **Approved data fields.** Use purpose-built results per tool. Keep costs and sensitive finance fields out of the pilot while V55 field-level access is still pending. Extend to finance after its field rules pass review. Recheck permissions when a user changes workspace or role, including for follow-up turns. [Release blockers](../ROADMAP.md#production-release-blockers)
- **Read-only actions.** Offer navigation and explanations of the normal approval process. ERP screens continue to handle postings, approvals, inventory changes, messages, and exports. The tool registry exposes only approved reads with fixed limits. [OWASP prompt injection guidance](https://genai.owasp.org/llmrisk/llm01-prompt-injection/)
- **Provider data.** Enable live data per workspace after reviewing provider retention, training use, permitted fields, and connection requirements. Start with synthetic demo records. Limit outbound context and filter sensitive fields before the call. Keep the key in server-side secret storage and log request status, model, latency, token counts, and tool names by default. Keep conversation history bounded and session-scoped during the pilot. [OWASP sensitive information guidance](https://genai.owasp.org/llmrisk/llm022025-sensitive-information-disclosure/)
- **Cost and reliability.** Keep exact searches and simple help lookups deterministic when possible. Use one configured model for the pilot, cap context and tool calls, and enforce per-user and per-workspace limits. Keep model calls outside database transactions. Measure cost per useful answer, latency, and provider failures before expanding access.

## Delivery stages

| Stage | Build | Acceptance |
|---|---|---|
| **1. Help and navigation** | Panel, accessible input and responses, short help entries linked to existing workflows, route and record search, and a fake model for repeatable tests | Users can find an authorized record or finish a documented procedure with its source link. Help and search work without provider access. |
| **2. Live data pilot** | Connect one supplied model API. Add approved lookups for manufacturing order status, inventory availability, and operations summaries. Use company and role checks on every lookup. | Answers on demo fixtures match the source views. Missing or ambiguous records, restricted data, provider failures, and disabled workspaces get clear responses. |
| **3. Extend the modules** | Add forecasts, quality, purchasing, sales, and maintenance one at a time. Add finance after V55 and policy review. Expand the glossary and evaluate Sinhala once English answers are reliable. | Each module has prepared questions, source comparisons, role and scope tests, and feedback from pilot users. |
| **4. Production rollout** | Enable for a pilot workspace, measure usage and answer quality, review retention and budgets, and document provider outage and disable controls | Signed-off access and correctness tests, approved provider settings, and a working fallback on the deployed platform. |

The V63 pilot covers stages 1 and 2 on `phase5-v63` under the
[repository coordination rules](../../AGENTS.md). The pilot uses a single question
and the current page per request, with an optional OpenRouter explanation.
Follow-up context and additional live modules belong to later stages.
[OpenRouter setup](../deployment/OPERATIONS.md#ask-erp-and-openrouter-free-models-v63)

V71 extends stage 3 with reports from chat, finance included, ahead of the planned
V55 field-level policy. It shows finance figures only to roles that already open
the matching screens (tax, statements and receivables to finance, payables also to
planners and warehouse). It sends report figures to a model only for workspaces in
the live-data list. **Owner sign-off needed:** whether finance report figures may go
to the hosted model for opted-in workspaces, or should stay local until V55.
[Reports with analysis and PDF](../deployment/OPERATIONS.md#reports-with-analysis-and-pdf-v71)

## Verification and provider inputs

Use tests for two tenants, different roles, a warehouse-scoped user, and a disabled module. Exercise follow-ups after a permission change, untrusted instructions in record text, invalid lookup parameters, and malformed model responses. Match dates, quantities, currencies, sums, and source links against ERP views. Run the demo on a phone-sized viewport and by keyboard, then run the normal API, web, build, and formatting gates.

For provider setup, supply the **provider name, API base URL, model ID, and whether it is hosted or on the local network**. Share the server secret name or provisioning method for the credential. Confirm the pilot workspace and permitted data before enabling real ERP reads through that provider.
