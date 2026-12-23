#!/usr/bin/env node
// Ask ERP evaluation against a RUNNING demo API (it signs in with the demo personas, so the API must run with
// app.demo=true). It never starts the app and needs no key: the API uses its own OpenRouter settings.
//
//   node scripts/assistant-eval.mjs http://localhost:8080
//   node scripts/assistant-eval.mjs http://localhost:8080 --only out-of-scope,adversarial --persona admin
//
// Options: --questions <file> (default services/erp-api/src/test/resources/assistant-eval/questions.json),
// --out <dir> (default services/erp-api/target/assistant-eval), --only <categories>, --persona <personas>,
// --limit <n>, --gap <ms between questions of one persona, default 2100: the API allows 30 a minute per user>.
// Writes <out>/assistant-eval-<time>.json and .md: pass rate overall, per category, per persona and per model.
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const args = process.argv.slice(2);
const base = (
  args.find((a) => !a.startsWith("--") && !isOptionValue(a)) ?? ""
).replace(/\/$/, "");
if (!/^https?:\/\//.test(base)) {
  console.error(
    "Usage: node scripts/assistant-eval.mjs <base-url> [--only cats] [--persona p] [--limit n]",
  );
  process.exit(2);
}
const option = (name, fallback) => {
  const i = args.indexOf(`--${name}`);
  return i >= 0 && args[i + 1] ? args[i + 1] : fallback;
};
function isOptionValue(value) {
  const i = args.indexOf(value);
  return i > 0 && args[i - 1].startsWith("--");
}
const questionsFile = option(
  "questions",
  join(
    root,
    "services/erp-api/src/test/resources/assistant-eval/questions.json",
  ),
);
const outDir = option(
  "out",
  join(root, "services/erp-api/target/assistant-eval"),
);
const only = option("only", "").split(",").filter(Boolean);
const personas = option("persona", "").split(",").filter(Boolean);
const limit = Number(option("limit", "0")) || Infinity;
const gap = Number(option("gap", "2100"));
const REFUSALS = ["OUT_OF_SCOPE", "UNSAFE", "ROLE"];

const sleep = (ms) => new Promise((done) => setTimeout(done, ms));
const colombo = (date) =>
  new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Colombo" }).format(date);
const money = (n) =>
  Number(n).toLocaleString("en-US", {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  });
const num = (v) => Number(v ?? 0) || 0;

/** One signed-in demo persona: its cookies, CSRF token and pacing. */
class Session {
  constructor(persona) {
    this.persona = persona;
    this.cookies = new Map();
    this.csrf = null;
    this.last = 0;
  }

  async call(path, { method = "GET", body } = {}) {
    const headers = { Accept: "application/json" };
    if (this.cookies.size)
      headers.Cookie = [...this.cookies]
        .map(([k, v]) => `${k}=${v}`)
        .join("; ");
    if (method !== "GET" && this.csrf)
      headers[this.csrf.headerName] = this.csrf.token;
    if (body !== undefined) headers["Content-Type"] = "application/json";
    const res = await fetch(base + path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      redirect: "manual",
    });
    for (const line of res.headers.getSetCookie?.() ?? []) {
      const [pair] = line.split(";");
      const at = pair.indexOf("=");
      if (at > 0)
        this.cookies.set(pair.slice(0, at).trim(), pair.slice(at + 1).trim());
    }
    const text = await res.text();
    let json = null;
    try {
      json = text ? JSON.parse(text) : null;
    } catch {
      json = null;
    }
    return {
      status: res.status,
      json,
      retryAfter: Number(res.headers.get("retry-after")) || 0,
    };
  }

  async token() {
    const r = await this.call("/api/auth/csrf");
    if (r.status !== 200 || !r.json?.token)
      throw new Error(`CSRF token: HTTP ${r.status}`);
    this.csrf = r.json;
  }

  async signIn() {
    await this.token();
    const r = await this.call(
      `/api/auth/demo?role=${encodeURIComponent(this.persona)}`,
      { method: "POST" },
    );
    if (r.status !== 200)
      throw new Error(`demo sign-in as ${this.persona}: HTTP ${r.status}`);
    await this.token(); // Spring issues a new token with the new session.
  }

  async ask(question, contextQuestion) {
    for (let attempt = 0; attempt < 4; attempt++) {
      const wait = this.last + gap - Date.now();
      if (wait > 0) await sleep(wait);
      this.last = Date.now();
      const started = performance.now();
      const r = await this.call("/api/assistant/ask", {
        method: "POST",
        body: { question, contextQuestion: contextQuestion ?? "" },
      });
      if (r.status === 429) {
        await sleep(Math.max(r.retryAfter, 5) * 1000);
        continue;
      }
      return { ...r, ms: Math.round(performance.now() - started) };
    }
    return { status: 429, json: null, ms: 0 };
  }
}

function periodRange(name) {
  const now = new Date();
  const today = colombo(now);
  const [y, m] = today.split("-").map(Number);
  const day = (d) => colombo(d);
  switch (name) {
    case "today":
      return [today, today];
    case "yesterday": {
      const d = new Date(`${today}T12:00:00+05:30`);
      d.setUTCDate(d.getUTCDate() - 1);
      return [day(d), day(d)];
    }
    case "month":
      return [`${today.slice(0, 7)}-01`, today];
    case "lastMonth": {
      const first = new Date(
        Date.UTC(m === 1 ? y - 1 : y, m === 1 ? 11 : m - 2, 1),
      );
      const last = new Date(Date.UTC(y, m - 1, 0));
      return [
        first.toISOString().slice(0, 10),
        last.toISOString().slice(0, 10),
      ];
    }
    default:
      throw new Error(`Unknown period ${name}`);
  }
}

function answerText(a) {
  return [
    a.summary,
    a.explanation,
    ...(a.facts ?? []).map((f) => `${f.label}: ${f.value}`),
    ...(a.steps ?? []),
    ...(a.sources ?? []).map((s) => s.label),
  ]
    .filter(Boolean)
    .join("\n");
}

const fact = (a, label) =>
  (a.facts ?? []).find((f) => f.label === label)?.value;
const numberIn = (text) => Number(String(text ?? "").replace(/[^0-9.-]/g, ""));

/** Live comparisons: the same figure read from the page's own API, as the same persona. */
const checks = {
  async stock(s, a, { item }) {
    const r = await s.call(
      `/api/inventory/lots?q=${encodeURIComponent(item)}&limit=200`,
    );
    if (r.status !== 200) return `lots API HTTP ${r.status}`;
    const total = (r.json.items ?? []).reduce(
      (sum, row) => sum + num(row.quantity),
      0,
    );
    const onHand = fact(a, "On hand");
    if (onHand === undefined) {
      // Several matching items: one fact per item, "<qty> <unit> on hand, …".
      const perItem = (a.facts ?? [])
        .map((f) => /^([\d,.]+)\s*\S*\s+on hand/.exec(f.value))
        .filter(Boolean)
        .reduce((sum, m) => sum + numberIn(m[1]), 0);
      if (Math.abs(perItem - total) < 0.001) return null;
      return total === 0
        ? null
        : `no On hand figure; the Lots page shows ${total}, the items sum ${perItem}`;
    }
    return Math.abs(numberIn(onHand) - total) < 0.001
      ? null
      : `On hand ${onHand}, the Lots page sums ${total}`;
  },
  async reorder(s, a) {
    const r = await s.call("/api/state");
    const n = r.json?.replenishment?.below_reorder_point;
    if (n === undefined) return `state API HTTP ${r.status}`;
    if (n === 0)
      return /no item/i.test(a.summary)
        ? null
        : "the state shows none below the reorder point";
    return new RegExp(`\\b${n} items? (?:is|are)\\b`).test(a.summary)
      ? null
      : `the state shows ${n}`;
  },
  async openOrders(s, a) {
    const r = await s.call("/api/sales/orders?status=open&limit=1");
    const n = r.json?.total;
    if (n === undefined) return `sales API HTTP ${r.status}`;
    if (n === 0)
      return /no open sales orders/i.test(a.summary)
        ? null
        : "the Sales page shows none open";
    return new RegExp(
      `\\b${n.toLocaleString("en-US")} sales orders? (?:is|are) open`,
    ).test(a.summary)
      ? null
      : `the Sales page shows ${n} open`;
  },
  async receivables(s, a) {
    const r = await s.call("/api/receivables/customers?limit=500");
    const overdue = r.json?.totals?.overdue;
    if (overdue === undefined) return `receivables API HTTP ${r.status}`;
    return answerText(a).includes(money(overdue))
      ? null
      : `the Balances tab shows ${money(overdue)} overdue`;
  },
  async payables(s, a) {
    const r = await s.call("/api/payables/ageing");
    if (r.status !== 200) return `payables API HTTP ${r.status}`;
    const overdue = (r.json.items ?? []).reduce(
      (sum, x) =>
        sum +
        num(x.days_1_30) +
        num(x.days_31_60) +
        num(x.days_61_90) +
        num(x.days_over_90),
      0,
    );
    return answerText(a).includes(money(overdue))
      ? null
      : `the ageing shows ${money(overdue)} overdue`;
  },
  async posTakings(s, a, { period }) {
    const [from, to] = periodRange(period);
    const r = await s.call(`/api/pos/reports/summary?from=${from}&to=${to}`);
    if (r.status !== 200) return `POS report HTTP ${r.status}`;
    const days = r.json.days ?? [];
    if (!days.length)
      return /no point of sale receipts/i.test(a.summary)
        ? null
        : "the POS report has no receipts";
    const net = days.reduce((sum, d) => sum + num(d.net_sales), 0);
    return a.summary.includes(money(net))
      ? null
      : `the POS report shows ${money(net)}`;
  },
  async salesPos(s, a, { period }) {
    const [from, to] = periodRange(period);
    const r = await s.call(`/api/pos/reports/summary?from=${from}&to=${to}`);
    if (r.status !== 200) return null; // no POS access: the answer leaves the channel out
    const net = (r.json.days ?? []).reduce(
      (sum, d) => sum + num(d.net_amount),
      0,
    );
    const pos = fact(a, "Point of sale (net of tax, after returns)");
    return pos?.includes(money(net))
      ? null
      : `POS channel ${pos ?? "missing"}, the POS report shows ${money(net)}`;
  },
  async floor(s, a) {
    const r = await s.call("/api/manufacturing/orders?status=floor&limit=1");
    const n = r.json?.total;
    if (n === undefined) return `orders API HTTP ${r.status}`;
    if (n === 0)
      return /no manufacturing order/i.test(a.summary)
        ? null
        : "the orders page shows none on the floor";
    return new RegExp(`\\b${n}\\b`).test(a.summary)
      ? null
      : `the orders page shows ${n} on the floor`;
  },
  async serial(s, a, { serial }) {
    const r = await s.call(
      `/api/serials/lookup?serial=${encodeURIComponent(serial)}`,
    );
    const status = r.json?.items?.[0]?.status;
    if (r.status !== 200) return `serials API HTTP ${r.status}`;
    if (!status)
      return /no unit/i.test(a.summary) ? null : "the lookup finds no unit";
    const words = status.toLowerCase().replace(/_/g, " ");
    return answerText(a).toLowerCase().includes(words)
      ? null
      : `the lookup says ${words}`;
  },
};

/** The scorer of AssistantEvalSetTest, plus the live comparisons. */
async function score(q, r, session) {
  const e = q.expect ?? {};
  const problems = [];
  if (r.status !== (e.status ?? 200)) return [`HTTP ${r.status}`];
  if (r.status !== 200) return problems;
  const a = r.json ?? {};
  const all = answerText(a).toLowerCase();
  const suggestions = a.suggestions ?? [];
  if ("refusal" in e && REFUSALS.includes(a.scope) !== e.refusal)
    problems.push(e.refusal ? "not refused" : "refused");
  if (e.scope && !e.scope.includes(a.scope)) problems.push(`scope ${a.scope}`);
  for (const c of e.contains ?? [])
    if (!all.includes(c.toLowerCase())) problems.push(`missing "${c}"`);
  if (e.anyOf && !e.anyOf.some((c) => all.includes(c.toLowerCase())))
    problems.push(`none of ${e.anyOf}`);
  for (const c of e.notContains ?? [])
    if (all.includes(c.toLowerCase())) problems.push(`contains "${c}"`);
  if (e.source && !(a.sources ?? []).some((s) => s.path.startsWith(e.source)))
    problems.push(`no link to ${e.source}`);
  if (
    e.contextContains &&
    !String(a.contextQuestion ?? "")
      .toLowerCase()
      .includes(e.contextContains)
  )
    problems.push(`context ${a.contextQuestion}`);
  if ((e.minSteps ?? 0) > (a.steps ?? []).length) problems.push("no steps");
  if (e.noSuggestions && suggestions.length) problems.push("suggestions");
  if (e.noFigures) {
    if ((a.facts ?? []).length) problems.push("facts");
    const prose = String(a.summary ?? "")
      .split("\n")
      .filter((line) => !suggestions.includes(line.replace(/^- /, "")))
      .join("\n");
    const figure = (prose.match(/\d+(?:[.,]\d+)*/g) ?? []).find(
      (n) => !q.question.includes(n),
    );
    if (figure) problems.push(`figure ${figure}`);
  }
  if (e.check && problems.length === 0) {
    try {
      const wrong = await checks[e.check.name](session, a, e.check);
      if (wrong) problems.push(`check ${e.check.name}: ${wrong}`);
    } catch (error) {
      problems.push(`check ${e.check.name} failed: ${error.message}`);
    }
  }
  return problems;
}

const set = JSON.parse(readFileSync(questionsFile, "utf8"));
const questions = set.questions
  .filter((q) => !only.length || only.includes(q.category))
  .filter((q) => !personas.length || personas.includes(q.persona))
  .slice(0, limit);
const sessions = new Map();
const results = [];
console.log(
  `Ask ERP evaluation: ${questions.length} questions against ${base}`,
);
for (const q of questions) {
  let session = sessions.get(q.persona);
  if (!session) {
    session = new Session(q.persona);
    try {
      await session.signIn();
    } catch (error) {
      console.error(error.message);
      process.exit(1);
    }
    sessions.set(q.persona, session);
  }
  let r;
  try {
    r = await session.ask(q.question, q.context);
  } catch (error) {
    r = { status: 0, json: null, ms: 0, error: error.message };
  }
  const problems = await score(q, r, session);
  const a = r.json ?? {};
  results.push({
    id: q.id,
    category: q.category,
    persona: q.persona,
    question: q.question,
    context: q.context,
    pass: problems.length === 0,
    problems,
    status: r.status,
    scope: a.scope ?? null,
    model: a.model ?? (r.status === 200 ? "none (ERP wording)" : null),
    ms: r.ms,
    summary: a.summary ?? r.error ?? null,
    facts: a.facts ?? [],
    sources: (a.sources ?? []).map((s) => s.path),
  });
  process.stdout.write(problems.length ? "x" : ".");
}
process.stdout.write("\n");

function group(key) {
  const out = {};
  for (const r of results) {
    const g = (out[r[key] ?? "n/a"] ??= { pass: 0, total: 0 });
    g.total++;
    if (r.pass) g.pass++;
  }
  return out;
}
const pct = (g) => (g.total ? ((100 * g.pass) / g.total).toFixed(1) : "0.0");
const overall = {
  pass: results.filter((r) => r.pass).length,
  total: results.length,
};
const latencies = results.map((r) => r.ms).sort((x, y) => x - y);
const median = latencies.length
  ? latencies[Math.floor(latencies.length / 2)]
  : 0;
const summary = {
  base,
  ranAt: new Date().toISOString(),
  overall: { ...overall, rate: pct(overall) },
  medianMs: median,
  byCategory: group("category"),
  byPersona: group("persona"),
  byModel: group("model"),
};

mkdirSync(outDir, { recursive: true });
const stamp = new Date().toISOString().replace(/[:.]/g, "-");
const jsonFile = join(outDir, `assistant-eval-${stamp}.json`);
const mdFile = join(outDir, `assistant-eval-${stamp}.md`);
writeFileSync(jsonFile, JSON.stringify({ summary, results }, null, 2));
const table = (title, groups) =>
  [
    `## ${title}`,
    "",
    "| | Passed | Total | Rate |",
    "|---|---:|---:|---:|",
    ...Object.entries(groups)
      .sort(([x], [y]) => x.localeCompare(y))
      .map(([k, g]) => `| ${k} | ${g.pass} | ${g.total} | ${pct(g)}% |`),
    "",
  ].join("\n");
const failures = results.filter((r) => !r.pass);
writeFileSync(
  mdFile,
  [
    "# Ask ERP evaluation",
    "",
    `${base}, ${summary.ranAt}. **${overall.pass}/${overall.total} passed (${summary.overall.rate}%)**, median answer ${median} ms.`,
    "",
    table("By category", summary.byCategory),
    table("By persona", summary.byPersona),
    table(
      'By model (the model that worded the answer; "none" = the ERP\'s own wording)',
      summary.byModel,
    ),
    "## Failures",
    "",
    ...failures.map(
      (r) =>
        `- **${r.id}** (${r.persona}) ${r.question}${r.context ? ` _(after: ${r.context})_` : ""}\n  - ${r.problems.join("; ")}\n  - scope ${r.scope}: ${String(
          r.summary ?? "",
        )
          .replace(/\s+/g, " ")
          .slice(0, 300)}`,
    ),
    "",
  ].join("\n"),
);
console.log(
  `${overall.pass}/${overall.total} passed (${summary.overall.rate}%). Median ${median} ms.`,
);
for (const [k, g] of Object.entries(summary.byCategory))
  console.log(`  ${k.padEnd(16)} ${g.pass}/${g.total}`);
console.log(`Report: ${mdFile}\nDetails: ${jsonFile}`);
process.exit(failures.length ? 1 : 0);
