"use strict";

/* ResearchDesk web page: submits a research job, polls it, and shows the report. No external libraries. */

const KEY_STORAGE = "researchdesk.apiKey";
const POLL_MS = 4000;

const $ = (id) => document.getElementById(id);

let currentJobId = null;
let pollTimer = null;
let tickTimer = null;
let currentMarkdown = "";

/* ---------- API ---------- */

function apiKey() {
  return localStorage.getItem(KEY_STORAGE) || "";
}

async function api(method, path, body) {
  const headers = { Accept: "application/json" };
  if (apiKey()) headers.Authorization = "Bearer " + apiKey();
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const response = await fetch(path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  let data = null;
  try {
    data = await response.json();
  } catch (e) {
    data = null;
  }
  return { ok: response.ok, status: response.status, data, retryAfter: response.headers.get("Retry-After") };
}

function problemText(result) {
  const detail = result.data && result.data.detail ? result.data.detail : "The request failed (HTTP " + result.status + ").";
  if (result.status === 401) return detail + " Check your API key.";
  const ref = result.data && result.data.errorId ? " (reference " + result.data.errorId + ")" : "";
  const wait = result.retryAfter ? " Try again in " + formatSeconds(Number(result.retryAfter)) + "." : "";
  return detail + ref + wait;
}

/* ---------- Markdown (safe subset: everything is escaped first) ---------- */

function escapeHtml(text) {
  return text.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
}

function safeUrl(url) {
  return /^https?:\/\/[^\s"'<>]+$/i.test(url) ? url : null;
}

function inline(text) {
  const codes = [];
  let out = escapeHtml(text).replace(/`([^`]+)`/g, (m, code) => {
    codes.push(code);
    return "\u0000" + (codes.length - 1) + "\u0000";
  });
  out = out.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (m, label, url) => {
    const href = safeUrl(url.replace(/&amp;/g, "&"));
    return href ? '<a href="' + escapeHtml(href) + '" target="_blank" rel="noopener noreferrer">' + label + "</a>" : m;
  });
  out = out.replace(/(^|[\s(])(https?:\/\/[^\s<)]+[^\s<).,;:])/g, (m, lead, url) => {
    const href = safeUrl(url.replace(/&amp;/g, "&"));
    return href ? lead + '<a href="' + escapeHtml(href) + '" target="_blank" rel="noopener noreferrer">' + url + "</a>" : m;
  });
  out = out.replace(/\*\*([^*]+)\*\*/g, "<strong>$1</strong>");
  out = out.replace(/(^|[^*\w])\*([^*\s][^*]*)\*(?!\w)/g, "$1<em>$2</em>");
  return out.replace(/\u0000(\d+)\u0000/g, (m, i) => "<code>" + codes[Number(i)] + "</code>");
}

function renderMarkdown(markdown) {
  const lines = markdown.replace(/\r\n?/g, "\n").split("\n");
  const html = [];
  let paragraph = [];
  let list = null;

  const flushParagraph = () => {
    if (paragraph.length) html.push("<p>" + inline(paragraph.join(" ")) + "</p>");
    paragraph = [];
  };
  const flushList = () => {
    if (list) html.push("<" + list.type + ">" + list.items.map((i) => "<li>" + inline(i) + "</li>").join("") + "</" + list.type + ">");
    list = null;
  };

  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (/^```/.test(line)) {
      flushParagraph(); flushList();
      const code = [];
      for (i++; i < lines.length && !/^```/.test(lines[i]); i++) code.push(lines[i]);
      html.push("<pre><code>" + escapeHtml(code.join("\n")) + "</code></pre>");
      continue;
    }
    let m;
    if ((m = /^(#{1,6})\s+(.*)$/.exec(line))) {
      flushParagraph(); flushList();
      const level = m[1].length;
      html.push("<h" + level + ">" + inline(m[2]) + "</h" + level + ">");
    } else if (/^\s*([-*_])\s*\1\s*\1[\s\-*_]*$/.test(line)) {
      flushParagraph(); flushList();
      html.push("<hr>");
    } else if ((m = /^\s*[-*+]\s+(.*)$/.exec(line))) {
      flushParagraph();
      if (!list || list.type !== "ul") { flushList(); list = { type: "ul", items: [] }; }
      list.items.push(m[1]);
    } else if ((m = /^\s*\d+[.)]\s+(.*)$/.exec(line))) {
      flushParagraph();
      if (!list || list.type !== "ol") { flushList(); list = { type: "ol", items: [] }; }
      list.items.push(m[1]);
    } else if ((m = /^>\s?(.*)$/.exec(line))) {
      flushParagraph(); flushList();
      html.push("<blockquote>" + inline(m[1]) + "</blockquote>");
    } else if (line.trim() === "") {
      flushParagraph(); flushList();
    } else if (list && /^\s{2,}\S/.test(line)) {
      list.items[list.items.length - 1] += " " + line.trim();
    } else {
      flushList();
      paragraph.push(line.trim());
    }
  }
  flushParagraph(); flushList();
  return html.join("\n");
}

/* ---------- Formatting ---------- */

function formatSeconds(seconds) {
  if (!isFinite(seconds) || seconds < 0) return "";
  if (seconds < 60) return Math.round(seconds) + " s";
  if (seconds < 3600) return Math.floor(seconds / 60) + " min " + Math.round(seconds % 60) + " s";
  return Math.floor(seconds / 3600) + " h " + Math.round((seconds % 3600) / 60) + " min";
}

function formatUsd(value) {
  return typeof value === "number" ? "$" + value.toFixed(2) : "–";
}

function formatWhen(iso) {
  const date = new Date(iso);
  return isNaN(date) ? "" : date.toLocaleString(undefined, { dateStyle: "medium", timeStyle: "short" });
}

const STATUS_TEXT = { QUEUED: "Queued", RUNNING: "Running", SUCCEEDED: "Done", FAILED: "Failed" };
const TYPE_TEXT = { research: "Standard", refine: "Thorough", pipeline: "Pipeline", search: "Search" };

/* ---------- API key panel ---------- */

function showKeyStatus() {
  $("key-status").textContent = apiKey() ? "API key saved" : "Add API key";
}

function toggleKeyPanel(open) {
  const panel = $("key-panel");
  const show = open === undefined ? panel.hidden : open;
  panel.hidden = !show;
  $("key-toggle").setAttribute("aria-expanded", String(show));
  if (show) $("key-input").focus();
}

/* ---------- Jobs ---------- */

function stopPolling() {
  clearTimeout(pollTimer);
  clearInterval(tickTimer);
  pollTimer = null;
  tickTimer = null;
}

function showJob(job) {
  currentJobId = job.id;
  const card = $("job-card");
  card.hidden = false;
  $("job-status").textContent = STATUS_TEXT[job.status] || job.status;
  $("job-status").className = "badge " + job.status;
  $("job-question").textContent = (TYPE_TEXT[job.type] || job.type) + " · " + job.question;

  const running = job.status === "QUEUED" || job.status === "RUNNING";
  $("job-progress").hidden = !running;
  clearInterval(tickTimer);
  if (running) {
    const since = new Date(job.startedAt || job.createdAt).getTime();
    const tick = () => {
      const elapsed = formatSeconds((Date.now() - since) / 1000);
      $("job-progress-text").textContent = job.status === "QUEUED"
        ? "Waiting for a free worker… " + elapsed
        : "Searching, analysing and writing the report… " + elapsed + ". You can leave this page and come back.";
    };
    tick();
    tickTimer = setInterval(tick, 1000);
  }

  const meta = $("job-meta");
  meta.replaceChildren();
  meta.hidden = true;
  $("job-error").hidden = true;
  $("job-actions").hidden = true;
  $("report").replaceChildren();
  currentMarkdown = "";

  if (job.status === "SUCCEEDED" && job.result) {
    currentMarkdown = job.result.answer || "";
    $("report").innerHTML = renderMarkdown(currentMarkdown || "_The run finished without a report._");
    $("job-actions").hidden = !currentMarkdown;
    const items = [];
    items.push(["Cost", formatUsd(job.estimatedCostUsd)]);
    if (job.startedAt && job.finishedAt) {
      items.push(["Time", formatSeconds((new Date(job.finishedAt) - new Date(job.startedAt)) / 1000)]);
    }
    if (Array.isArray(job.result.scores) && job.result.scores.length) {
      items.push(["Quality scores", job.result.scores.map((s) => s + "/10").join(" → ")]);
    }
    if (job.result.stopReason && !["report_completed", "meets_criteria"].includes(job.result.stopReason)) {
      items.push(["Ended", String(job.result.stopReason).replace(/_/g, " ")]);
    }
    const fc = job.result.factCheck;
    if (fc && typeof fc === "object" && typeof fc.claims_checked === "number") {
      const issues = Array.isArray(fc.issues) ? fc.issues.length : 0;
      items.push(["Fact-check", fc.claims_checked + " claims checked"
        + (issues ? ", " + issues + (fc.corrected ? " corrected" : " flagged") : ", no issues")]);
    }
    for (const [label, value] of items) {
      const div = document.createElement("div");
      const dt = document.createElement("dt");
      const dd = document.createElement("dd");
      dt.textContent = label;
      dd.textContent = value;
      div.append(dt, dd);
      meta.append(div);
    }
    meta.hidden = false;
  } else if (job.status === "FAILED") {
    const error = job.error || {};
    const ref = error.errorId ? " (reference " + error.errorId + ")" : "";
    $("job-error").textContent = (error.detail || "The research failed.") + ref;
    $("job-error").hidden = false;
  }
}

async function poll(id) {
  if (id !== currentJobId) return;
  const result = await api("GET", "/api/v1/jobs/" + encodeURIComponent(id));
  if (id !== currentJobId) return;
  if (!result.ok) {
    stopPolling();
    $("job-error").textContent = problemText(result);
    $("job-error").hidden = false;
    $("job-progress").hidden = true;
    return;
  }
  showJob(result.data);
  if (result.data.status === "QUEUED" || result.data.status === "RUNNING") {
    pollTimer = setTimeout(() => poll(id), POLL_MS);
  } else {
    loadHistory();
  }
}

function openJob(id) {
  stopPolling();
  currentJobId = id;
  history.replaceState(null, "", "#job=" + encodeURIComponent(id));
  poll(id);
  $("job-card").scrollIntoView({ behavior: "smooth", block: "start" });
}

async function startResearch(event) {
  event.preventDefault();
  const question = $("question").value.trim();
  const message = $("ask-message");
  message.className = "message";
  if (!question) {
    message.textContent = "Write a question first.";
    return;
  }
  const mode = document.querySelector('input[name="mode"]:checked').value;
  const path = mode === "refine" ? "/api/v1/jobs/research/refine" : "/api/v1/jobs/research";
  $("ask-button").disabled = true;
  message.textContent = "Starting…";
  try {
    const result = await api("POST", path, { question, factCheck: $("fact-check").checked });
    if (!result.ok) {
      message.className = "message bad";
      message.textContent = problemText(result);
      if (result.status === 401) toggleKeyPanel(true);
      return;
    }
    message.textContent = "Started. The report will appear below.";
    openJob(result.data.id);
    loadHistory();
    loadUsage();
  } catch (e) {
    message.className = "message bad";
    message.textContent = "Could not reach the service. Check your connection and try again.";
  } finally {
    $("ask-button").disabled = false;
  }
}

/* ---------- History and usage ---------- */

async function loadHistory() {
  const list = $("history");
  const result = await api("GET", "/api/v1/jobs");
  list.replaceChildren();
  if (!result.ok) {
    $("history-empty").textContent = result.status === 401 ? "Add your API key to see your reports." : problemText(result);
    $("history-empty").hidden = false;
    return;
  }
  $("history-empty").textContent = "No reports yet.";
  $("history-empty").hidden = result.data.length > 0;
  for (const job of result.data) {
    const li = document.createElement("li");
    const button = document.createElement("button");
    button.type = "button";
    const badge = document.createElement("span");
    badge.className = "badge " + job.status;
    badge.textContent = STATUS_TEXT[job.status] || job.status;
    const q = document.createElement("span");
    q.className = "q";
    q.textContent = job.question;
    q.title = job.question;
    const when = document.createElement("span");
    when.className = "when";
    when.textContent = (TYPE_TEXT[job.type] || job.type) + " · " + formatWhen(job.createdAt);
    button.append(badge, q, when);
    button.addEventListener("click", () => openJob(job.id));
    li.append(button);
    list.append(li);
  }
}

async function loadUsage() {
  const result = await api("GET", "/api/v1/usage");
  const box = $("usage");
  if (!result.ok) {
    box.hidden = true;
    return;
  }
  const u = result.data;
  $("usage-text").textContent = "Spent today: " + formatUsd(u.spentUsd) + " of " + formatUsd(u.dailyBudgetUsd)
    + " · resets at midnight UTC";
  $("usage-bar").style.width = Math.min(100, (100 * u.spentUsd) / u.dailyBudgetUsd) + "%";
  box.hidden = false;
}

/* ---------- Report actions ---------- */

async function copyReport() {
  try {
    await navigator.clipboard.writeText(currentMarkdown);
    $("copy-report").textContent = "Copied";
  } catch (e) {
    $("copy-report").textContent = "Copy failed";
  }
  setTimeout(() => { $("copy-report").textContent = "Copy Markdown"; }, 2000);
}

function downloadReport() {
  const title = (/^#\s+(.+)$/m.exec(currentMarkdown) || [null, "report"])[1];
  const name = title.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 60) || "report";
  const url = URL.createObjectURL(new Blob([currentMarkdown], { type: "text/markdown" }));
  const link = document.createElement("a");
  link.href = url;
  link.download = name + ".md";
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/* ---------- Start ---------- */

document.addEventListener("DOMContentLoaded", () => {
  showKeyStatus();
  $("key-toggle").addEventListener("click", () => toggleKeyPanel());
  $("key-form").addEventListener("submit", (event) => {
    event.preventDefault();
    const key = $("key-input").value.trim();
    if (!key) return;
    localStorage.setItem(KEY_STORAGE, key);
    $("key-input").value = "";
    $("key-message").textContent = "Saved in this browser.";
    showKeyStatus();
    loadHistory();
    loadUsage();
  });
  $("key-clear").addEventListener("click", () => {
    localStorage.removeItem(KEY_STORAGE);
    $("key-message").textContent = "Forgotten.";
    showKeyStatus();
    loadHistory();
    loadUsage();
  });
  $("question").addEventListener("input", () => {
    $("question-count").textContent = String($("question").value.length);
  });
  $("ask-form").addEventListener("submit", startResearch);
  $("history-refresh").addEventListener("click", () => { loadHistory(); loadUsage(); });
  $("copy-report").addEventListener("click", copyReport);
  $("download-report").addEventListener("click", downloadReport);

  const hash = /^#job=([\w-]+)$/.exec(location.hash);
  if (hash) openJob(hash[1]);
  loadHistory();
  loadUsage();
});
