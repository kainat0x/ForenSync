(() => {
  "use strict";

  const CHART_COLORS = [
    "#10b981",
    "#38bdf8",
    "#3b82f6",
    "#34d399",
    "#0ea5e9",
    "#22c55e",
    "#60a5fa",
    "#2dd4bf"
  ];

  const SECTION_TITLES = {
    overview: "Forensic Triage Overview",
    evidence: "Evidence Management & Ingestion",
    hashing: "SHA-256 Hash Verification",
    metadata: "Filesystem & Magic-Byte Metadata Analysis",
    keywords: "Keyword Search & Hit Inspection",
    timeline: "Chronological Timeline Analysis",
    performance: "Parallel Performance Analytics",
    reports: "Exported Case Reports (PDF & CSV)"
  };

  let appState = null;
  let pollTimer = null;
  let activeReportFile = null;

  const $ = (id) => document.getElementById(id);

  function escapeHtml(str) {
    if (str === null || str === undefined) return "";
    return String(str)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function formatBytes(bytes) {
    const num = Number(bytes || 0);
    if (num < 1024) return `${num} B`;
    if (num < 1024 * 1024) return `${(num / 1024).toFixed(1)} KB`;
    if (num < 1024 * 1024 * 1024) return `${(num / (1024 * 1024)).toFixed(2)} MB`;
    return `${(num / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  }

  async function apiJson(url, options = {}) {
    const res = await fetch(url, options);
    const text = await res.text();
    let data = {};
    try {
      data = text ? JSON.parse(text) : {};
    } catch {
      throw new Error(`Invalid JSON from ${url}`);
    }
    if (!res.ok) {
      throw new Error(data.error || `Request failed (${res.status})`);
    }
    return data;
  }

  function switchSection(sectionName) {
    document.querySelectorAll(".nav-item").forEach((btn) => {
      btn.classList.toggle("active", btn.dataset.section === sectionName);
    });
    document.querySelectorAll(".view-section").forEach((sec) => {
      sec.classList.toggle("active", sec.id === `section-${sectionName}`);
    });
    $("pageTitle").textContent = SECTION_TITLES[sectionName] || "ForenSync";
  }

  async function refreshState() {
    const state = await apiJson("/api/state");
    appState = state;
    renderAll(state);
    if (state.status && state.status.running) {
      startStatusPolling();
    } else {
      stopStatusPolling();
    }
  }

  function startStatusPolling() {
    if (pollTimer) return;
    pollTimer = setInterval(async () => {
      try {
        const status = await apiJson("/api/status");
        renderStatus(status);
        if (!status.running) {
          stopStatusPolling();
          await refreshState();
        }
      } catch (err) {
        console.error(err);
      }
    }, 450);
  }

  function stopStatusPolling() {
    if (pollTimer) {
      clearInterval(pollTimer);
      pollTimer = null;
    }
  }

  function renderAll(state) {
    renderStatus(state.status);
    renderSystemAndPaths(state);
    renderStagedUploads(state.stagedUploads || []);
    renderReportsList(state.exportedReports || []);

    if (!state.hasData) {
      renderEmptyState(state);
      return;
    }

    renderCaseHeader(state);
    renderKpis(state);
    renderBarChart($("perfBarChart"), state.benchmarks || [], false);
    renderBarChart($("perfDetailChart"), state.benchmarks || [], true);
    renderDoughnutChart(state.categories || []);
    renderTimelineViz($("overviewTimelineViz"), state.timeline || [], state.timelineSummary || {}, true);
    renderTimelineViz($("fullTimelineChart"), state.timeline || [], state.timelineSummary || {}, false);
    renderRecentActivity(state.timeline || []);
    renderInventoryTable();
    renderHashingTable();
    renderMetadataSection(state);
    renderKeywordsTable();
    renderTimelineTable();
    renderPerformanceSection(state);
  }

  function renderStatus(status) {
    if (!status) return;
    const phase = status.phase || "IDLE";
    const pill = $("statusPhasePill");
    const dot = $("sidebarStatusDot");

    pill.textContent = phase;
    pill.className = "status-pill";
    dot.className = "dot";

    if (status.running) {
      pill.classList.add("running");
      dot.classList.add("running");
    } else if (phase === "COMPLETED") {
      pill.classList.add("completed");
      dot.classList.add("ok");
    } else if (phase === "ERROR") {
      pill.classList.add("error");
      dot.classList.add("error");
    }

    $("sidebarStatusText").textContent = phase;
    $("statusMessage").textContent = status.message || "";

    const order = ["DISCOVERING", "SEQUENTIAL", "THREAD_QUEUE", "FORK_JOIN", "EXPORTING", "COMPLETED"];
    const activeIdx = phase === "WARMUP" ? 0 : phase === "VERIFYING" ? 3 : order.indexOf(phase);
    document.querySelectorAll(".pipe-step").forEach((el) => {
      const idx = order.indexOf(el.dataset.phase);
      el.classList.remove("done", "active");
      if (phase === "COMPLETED") {
        el.classList.add("done");
      } else if (activeIdx >= 0) {
        if (idx < activeIdx) el.classList.add("done");
        else if (idx === activeIdx) el.classList.add("active");
      }
    });
  }

  function renderSystemAndPaths(state) {
    const sys = state.system || {};
    $("systemSpecs").textContent = `Java ${sys.javaVersion || "21"} · ${sys.availableProcessors || "?"} CPU cores · ${sys.osName || ""}`;

    const paths = state.paths || {};
    $("uploadDirLabel").textContent = `Staging directory: ${paths.uploadDirectory || "uploaded-evidence"}`;
    $("reportsDirLabel").textContent = `Output directory: ${paths.reportsDirectory || "reports"}`;

    if (!$("cfgTargetDir").value && paths.activeTarget) {
      $("cfgTargetDir").value = paths.activeTarget;
    } else if (!$("cfgTargetDir").value && paths.defaultSampleDirectory) {
      $("cfgTargetDir").placeholder = paths.defaultSampleDirectory;
    }

    if (!$("cfgThreads").dataset.touched && sys.defaultThreads) {
      $("cfgThreads").value = sys.defaultThreads;
      $("benchThreadsInput").value = sys.defaultThreads;
    }
  }

  function renderEmptyState(state) {
    $("caseHeaderMeta").textContent = state.paths?.activeTarget
      ? `Active target ready: ${state.paths.activeTarget} (click Run Triage Benchmark)`
      : "No case executed yet — upload evidence, generate sample data, or enter a target directory.";

    $("kpiTotalFiles").textContent = "0";
    $("kpiTotalBytes").textContent = "0 B discovered";
    $("kpiProcessedFiles").textContent = "0";
    $("kpiEquivBadge").textContent = "Awaiting triage run";
    $("kpiMatchingFiles").textContent = "0";
    $("kpiKeywordHits").textContent = "0";
    $("kpiActiveKeywords").textContent = "No active run";
    $("kpiTimelineEvents").textContent = "0";
    $("bestSpeedupBadge").textContent = "—";
    $("categoryCountBadge").textContent = "0 types";

    $("metaCategoryTotal").textContent = "0";
    $("metaHiddenCount").textContent = "0";
    $("metaReadOnlyCount").textContent = "0";
    $("metaSymlinkErrorCount").textContent = "0 / 0";

    const emptyMsg = `<div class="empty-state">No real triage results yet. Click <strong>Generate Sample &amp; Run</strong> or configure a target directory in <strong>Evidence Management</strong>.</div>`;
    $("perfBarChart").innerHTML = emptyMsg;
    $("perfDetailChart").innerHTML = emptyMsg;
    $("categoryDoughnutChart").innerHTML = "";
    $("categoryLegend").innerHTML = `<div class="muted" style="color:#93accf">No evidence categories to display yet.</div>`;
    $("overviewTimelineViz").innerHTML = emptyMsg;
    $("fullTimelineChart").innerHTML = emptyMsg;
    $("equivalenceBanner").className = "equiv-box";
    $("equivalenceBanner").textContent = "Run a benchmark to verify Sequential vs. Parallel equivalence.";
    $("perfDetailCards").innerHTML = "";

    $("recentActivityBody").innerHTML = `<tr><td colspan="4" class="muted">No forensic activity recorded yet.</td></tr>`;
    $("inventoryBody").innerHTML = `<tr><td colspan="5" class="muted">No evidence inventory yet.</td></tr>`;
    $("hashingBody").innerHTML = `<tr><td colspan="5" class="muted">No SHA-256 hashes computed yet.</td></tr>`;
    $("metadataBody").innerHTML = `<tr><td colspan="8" class="muted">No metadata records extracted yet.</td></tr>`;
    $("keywordsBody").innerHTML = `<tr><td colspan="5" class="muted">No keyword matches yet.</td></tr>`;
    $("timelineBody").innerHTML = `<tr><td colspan="4" class="muted">No timeline events yet.</td></tr>`;
    $("performanceBody").innerHTML = `<tr><td colspan="10" class="muted">No benchmark runs yet.</td></tr>`;
  }

  function renderCaseHeader(state) {
    const c = state.caseInfo;
    $("caseHeaderMeta").textContent =
      `Case ${c.caseId} · Examiner: ${c.examiner} · Target: ${c.targetDirectory} · ${c.threads} threads · Discovery: ${Number(c.discoveryDurationMs).toFixed(2)} ms`;

    $("cfgCaseId").value = c.caseId;
    $("cfgExaminer").value = c.examiner;
    $("cfgTargetDir").value = c.targetDirectory;
    const kwText = (c.keywords || []).join(", ");
    $("cfgKeywords").value = kwText;
    $("rerunKeywordsInput").value = kwText;
    $("cfgThreads").value = c.threads;
    $("benchThreadsInput").value = c.threads;
    $("cfgRuns").value = c.benchmarkRuns;
    $("benchRunsInput").value = c.benchmarkRuns;
    $("cfgWarmup").checked = Boolean(c.includeWarmup);
  }

  function renderKpis(state) {
    const s = state.summary;
    const c = state.caseInfo;
    const eq = state.equivalence;

    $("kpiTotalFiles").textContent = s.totalEvidenceFiles;
    $("kpiTotalBytes").textContent = `${formatBytes(s.totalBytesProcessed)} total evidence`;
    $("kpiProcessedFiles").textContent = s.processedFiles;
    $("kpiEquivBadge").textContent = eq.equivalent ? "Equivalence: PASS" : "Equivalence: FAIL";
    $("kpiMatchingFiles").textContent = s.matchingFiles;
    $("kpiKeywordHits").textContent = s.totalKeywordHits;
    $("kpiActiveKeywords").textContent = (c.keywords && c.keywords.length)
      ? `Keywords: ${c.keywords.join(", ")}`
      : "No keywords configured";
    $("kpiTimelineEvents").textContent = s.totalTimelineEvents;
  }

  function renderBarChart(container, benchmarks, detailed) {
    if (!benchmarks || benchmarks.length === 0) {
      container.innerHTML = `<div class="empty-state">No benchmark data available.</div>`;
      return;
    }

    const maxTotal = Math.max(...benchmarks.map((b) => Number(b.totalMs)), 0.01);
    const best = benchmarks.reduce((acc, b) => (b.speedup > acc.speedup ? b : acc), benchmarks[0]);
    if (!detailed) {
      $("bestSpeedupBadge").textContent = `Best: ${Number(best.speedup).toFixed(2)}x (${shortMode(best.mode)})`;
    }

    const width = 560;
    const height = detailed ? 240 : 210;
    const padLeft = 140;
    const padRight = 105;
    const padTop = 18;
    const rowH = (height - padTop - 24) / benchmarks.length;
    const barMaxW = width - padLeft - padRight;

    let svg = `<svg viewBox="0 0 ${width} ${height}" width="100%" height="${height}" role="img" aria-label="Sequential vs Parallel Performance Bar Chart">`;

    benchmarks.forEach((b, idx) => {
      const y = padTop + idx * rowH + rowH * 0.22;
      const barH = Math.min(28, rowH * 0.56);
      const totalW = Math.max(4, (Number(b.totalMs) / maxTotal) * barMaxW);
      const triageW = b.totalMs > 0 ? (Number(b.triageMs) / Number(b.totalMs)) * totalW : totalW;
      const sortW = Math.max(0, totalW - triageW);

      const label = shortMode(b.mode);
      const barColor = b.mode === "SEQUENTIAL" ? "#64748b" : b.mode === "THREAD_QUEUE" ? "#38bdf8" : "#10b981";
      const sortColor = "#f59e0b";

      svg += `<text x="${padLeft - 10}" y="${y + barH * 0.68}" text-anchor="end" fill="#dbeafe" font-size="12" font-weight="600">${escapeHtml(label)}</text>`;
      svg += `<rect x="${padLeft}" y="${y}" width="${barMaxW}" height="${barH}" rx="5" fill="rgba(148,163,184,0.12)" />`;
      svg += `<rect x="${padLeft}" y="${y}" width="${triageW.toFixed(1)}" height="${barH}" rx="4" fill="${barColor}" />`;
      if (sortW > 1) {
        svg += `<rect x="${(padLeft + triageW).toFixed(1)}" y="${y}" width="${sortW.toFixed(1)}" height="${barH}" rx="2" fill="${sortColor}" />`;
      }
      const metricLabel = `${Number(b.totalMs).toFixed(2)} ms (${Number(b.speedup).toFixed(2)}x)`;
      svg += `<text x="${padLeft + totalW + 8}" y="${y + barH * 0.68}" fill="#e6f0fb" font-size="11.5" font-family="monospace">${escapeHtml(metricLabel)}</text>`;
    });

    svg += `<rect x="${padLeft}" y="${height - 16}" width="10" height="10" rx="2" fill="#38bdf8" />`;
    svg += `<text x="${padLeft + 15}" y="${height - 7}" fill="#93accf" font-size="11">Threads+Queue</text>`;
    svg += `<rect x="${padLeft + 110}" y="${height - 16}" width="10" height="10" rx="2" fill="#10b981" />`;
    svg += `<text x="${padLeft + 125}" y="${height - 7}" fill="#93accf" font-size="11">Fork/Join</text>`;
    svg += `<rect x="${padLeft + 195}" y="${height - 16}" width="10" height="10" rx="2" fill="#f59e0b" />`;
    svg += `<text x="${padLeft + 210}" y="${height - 7}" fill="#93accf" font-size="11">Merge Sort</text>`;
    svg += `</svg>`;

    container.innerHTML = svg;
  }

  function shortMode(mode) {
    if (mode === "SEQUENTIAL") return "Sequential (1T)";
    if (mode === "THREAD_QUEUE") return "Threads + Queue";
    if (mode === "FORK_JOIN") return "Fork / Join";
    return mode;
  }

  function renderDoughnutChart(categories) {
    const svgBox = $("categoryDoughnutChart");
    const legendBox = $("categoryLegend");
    if (!categories || categories.length === 0) {
      svgBox.innerHTML = "";
      legendBox.innerHTML = `<div class="muted" style="color:#93accf">No files classified.</div>`;
      $("categoryCountBadge").textContent = "0 types";
      return;
    }

    const total = categories.reduce((sum, c) => sum + c.count, 0);
    $("categoryCountBadge").textContent = `${categories.length} categories`;

    const size = 180;
    const cx = 90;
    const cy = 90;
    const r = 64;
    const circumference = 2 * Math.PI * r;
    let offset = 0;

    let circles = "";
    let legendHtml = "";

    categories.forEach((cat, i) => {
      const color = CHART_COLORS[i % CHART_COLORS.length];
      const fraction = total > 0 ? cat.count / total : 0;
      const dash = fraction * circumference;
      const pct = total > 0 ? ((cat.count / total) * 100).toFixed(1) : "0.0";

      circles += `<circle cx="${cx}" cy="${cy}" r="${r}" fill="transparent" stroke="${color}" stroke-width="24"
        stroke-dasharray="${dash.toFixed(2)} ${(circumference - dash).toFixed(2)}"
        stroke-dashoffset="${(-offset).toFixed(2)}"
        transform="rotate(-90 ${cx} ${cy})" />`;
      offset += dash;

      legendHtml += `
        <div class="legend-item">
          <span class="legend-left">
            <span class="legend-swatch" style="background:${color}"></span>
            <span>${escapeHtml(cat.category)}</span>
          </span>
          <span class="mono">${cat.count} (${pct}%)</span>
        </div>`;
    });

    svgBox.innerHTML = `
      <svg viewBox="0 0 ${size} ${size}" width="180" height="180" role="img" aria-label="Evidence File Categories Doughnut Chart">
        <circle cx="${cx}" cy="${cy}" r="${r}" fill="transparent" stroke="rgba(148,163,184,0.16)" stroke-width="24" />
        ${circles}
        <text x="${cx}" y="${cy - 4}" text-anchor="middle" fill="#e6f0fb" font-size="22" font-weight="700">${total}</text>
        <text x="${cx}" y="${cy + 15}" text-anchor="middle" fill="#93accf" font-size="11">files</text>
      </svg>`;
    legendBox.innerHTML = legendHtml;
  }

  function renderTimelineViz(container, timeline, summary, compact) {
    if (!timeline || timeline.length === 0) {
      container.innerHTML = `<div class="empty-state">No timeline events to visualize.</div>`;
      return;
    }

    const times = timeline.map((ev) => Date.parse(ev.timestamp)).filter((t) => !Number.isNaN(t));
    const minT = Math.min(...times);
    const maxT = Math.max(...times);
    const bucketCount = compact ? 10 : 16;
    const span = Math.max(1, maxT - minT);

    const buckets = Array.from({ length: bucketCount }, () => ({
      CREATED: 0,
      MODIFIED: 0,
      ACCESSED: 0,
      KEYWORD_HIT: 0,
      total: 0
    }));

    timeline.forEach((ev) => {
      const t = Date.parse(ev.timestamp);
      const idx = span === 1 ? 0 : Math.min(bucketCount - 1, Math.floor(((t - minT) / span) * bucketCount));
      if (buckets[idx][ev.eventType] !== undefined) {
        buckets[idx][ev.eventType]++;
      }
      buckets[idx].total++;
    });

    const maxBucket = Math.max(...buckets.map((b) => b.total), 1);
    const w = 560;
    const h = compact ? 155 : 185;
    const padX = 24;
    const padTop = 18;
    const plotH = h - padTop - 42;
    const colW = (w - padX * 2) / bucketCount;

    let bars = "";
    buckets.forEach((b, idx) => {
      const x = padX + idx * colW + 3;
      const bw = Math.max(8, colW - 6);
      let yCursor = padTop + plotH;

      const layers = [
        ["CREATED", "#38bdf8"],
        ["MODIFIED", "#10b981"],
        ["ACCESSED", "#60a5fa"],
        ["KEYWORD_HIT", "#f43f5e"]
      ];
      layers.forEach(([type, color]) => {
        if (b[type] > 0) {
          const lh = Math.max(2, (b[type] / maxBucket) * plotH);
          yCursor -= lh;
          bars += `<rect x="${x.toFixed(1)}" y="${yCursor.toFixed(1)}" width="${bw.toFixed(1)}" height="${lh.toFixed(1)}" rx="2" fill="${color}" />`;
        }
      });
    });

    const startLabel = new Date(minT).toISOString().slice(0, 19).replace("T", " ");
    const endLabel = new Date(maxT).toISOString().slice(0, 19).replace("T", " ");

    container.innerHTML = `
      <svg viewBox="0 0 ${w} ${h}" width="100%" height="${h}" role="img" aria-label="Forensic Timeline Distribution">
        <line x1="${padX}" y1="${padTop + plotH}" x2="${w - padX}" y2="${padTop + plotH}" stroke="rgba(148,163,184,0.28)" />
        ${bars}
        <text x="${padX}" y="${h - 22}" fill="#93accf" font-size="10.5" font-family="monospace">${escapeHtml(startLabel)} UTC</text>
        <text x="${w - padX}" y="${h - 22}" text-anchor="end" fill="#93accf" font-size="10.5" font-family="monospace">${escapeHtml(endLabel)} UTC</text>
        <text x="${padX}" y="${h - 5}" fill="#38bdf8" font-size="10.5">CREATED: ${summary.CREATED || 0}</text>
        <text x="${padX + 105}" y="${h - 5}" fill="#10b981" font-size="10.5">MODIFIED: ${summary.MODIFIED || 0}</text>
        <text x="${padX + 215}" y="${h - 5}" fill="#60a5fa" font-size="10.5">ACCESSED: ${summary.ACCESSED || 0}</text>
        <text x="${padX + 325}" y="${h - 5}" fill="#fb7185" font-size="10.5">KEYWORD_HIT: ${summary.KEYWORD_HIT || 0}</text>
      </svg>`;
  }

  function renderRecentActivity(timeline) {
    const tbody = $("recentActivityBody");
    if (!timeline.length) {
      tbody.innerHTML = `<tr><td colspan="4" class="muted">No events found.</td></tr>`;
      return;
    }
    const prioritized = timeline.filter((e) => e.eventType === "KEYWORD_HIT").concat(timeline);
    const seen = new Set();
    const rows = [];
    for (const ev of prioritized) {
      const key = `${ev.timestamp}|${ev.eventType}|${ev.relativePath}|${ev.detail}`;
      if (!seen.has(key)) {
        seen.add(key);
        rows.push(ev);
      }
      if (rows.length >= 12) break;
    }
    tbody.innerHTML = rows.map((ev) => `
      <tr>
        <td class="mono">${escapeHtml(ev.timestamp)}</td>
        <td><span class="tag ${escapeHtml(ev.eventType)}">${escapeHtml(ev.eventType)}</span></td>
        <td class="mono">${escapeHtml(ev.relativePath)}</td>
        <td>${escapeHtml(ev.detail)}</td>
      </tr>`).join("");
  }

  function renderStagedUploads(files) {
    const box = $("stagedUploadsList");
    if (!files.length) {
      box.innerHTML = `<div class="muted">No files currently staged in upload directory.</div>`;
      return;
    }
    box.innerHTML = files.map((f) => `
      <div class="staged-item">
        <span class="mono">${escapeHtml(f.name)}</span>
        <span class="muted" style="margin:0">${formatBytes(f.sizeBytes)}</span>
      </div>`).join("");
  }

  function renderInventoryTable() {
    if (!appState || !appState.hasData) return;
    const q = ($("inventoryFilter").value || "").trim().toLowerCase();
    const records = (appState.records || []).filter((r) =>
      !q || r.relativePath.toLowerCase().includes(q) || r.detectedType.toLowerCase().includes(q)
    );
    const tbody = $("inventoryBody");
    if (!records.length) {
      tbody.innerHTML = `<tr><td colspan="5" class="muted">No files match current filter.</td></tr>`;
      return;
    }
    tbody.innerHTML = records.slice(0, 300).map((r) => `
      <tr>
        <td class="mono">${escapeHtml(r.relativePath)}</td>
        <td class="mono">${formatBytes(r.sizeBytes)}</td>
        <td><span class="tag">${escapeHtml(r.detectedType)}</span></td>
        <td class="mono">${escapeHtml(r.modifiedAt)}</td>
        <td class="mono">${r.totalKeywordHits}</td>
      </tr>`).join("");
  }

  function renderHashingTable() {
    if (!appState || !appState.hasData) return;
    const q = ($("hashFilter").value || "").trim().toLowerCase();
    const records = (appState.records || []).filter((r) =>
      !q || r.relativePath.toLowerCase().includes(q) || r.sha256.toLowerCase().includes(q)
    );
    const tbody = $("hashingBody");
    if (!records.length) {
      tbody.innerHTML = `<tr><td colspan="5" class="muted">No matching file hashes found.</td></tr>`;
      return;
    }
    tbody.innerHTML = records.slice(0, 300).map((r) => `
      <tr>
        <td class="mono">${escapeHtml(r.relativePath)}</td>
        <td class="mono">${formatBytes(r.sizeBytes)}</td>
        <td><span class="tag">${escapeHtml(r.detectedType)}</span></td>
        <td class="mono">${escapeHtml(r.sha256)}</td>
        <td><button class="copy-btn" data-copy="${escapeHtml(r.sha256)}">Copy</button></td>
      </tr>`).join("");
  }

  function renderMetadataSection(state) {
    const s = state.summary || {};
    const cats = state.categories || [];
    $("metaCategoryTotal").textContent = cats.length;
    $("metaHiddenCount").textContent = s.hiddenFiles || 0;
    $("metaReadOnlyCount").textContent = s.readOnlyFiles || 0;
    $("metaSymlinkErrorCount").textContent = `${s.symbolicLinks || 0} / ${s.errorFiles || 0}`;

    const catSelect = $("metaCategoryFilter");
    const prev = catSelect.value;
    catSelect.innerHTML = `<option value="ALL">All Categories</option>` +
      cats.map((c) => `<option value="${escapeHtml(c.category)}">${escapeHtml(c.category)} (${c.count})</option>`).join("");
    if ([...catSelect.options].some((o) => o.value === prev)) {
      catSelect.value = prev;
    }
    renderMetadataTable();
  }

  function renderMetadataTable() {
    if (!appState || !appState.hasData) return;
    const cat = $("metaCategoryFilter").value;
    const attr = $("metaAttrFilter").value;
    const q = ($("metaSearchInput").value || "").trim().toLowerCase();

    const filtered = (appState.records || []).filter((r) => {
      if (cat !== "ALL" && r.category !== cat) return false;
      if (attr === "HIDDEN" && !r.hidden) return false;
      if (attr === "READ_ONLY" && !r.readOnly) return false;
      if (attr === "SYMLINK" && !r.symbolicLink) return false;
      if (!q) return true;
      return r.relativePath.toLowerCase().includes(q)
        || r.detectedType.toLowerCase().includes(q)
        || (r.extension || "").toLowerCase().includes(q);
    });

    const tbody = $("metadataBody");
    if (!filtered.length) {
      tbody.innerHTML = `<tr><td colspan="8" class="muted">No metadata records match current filter.</td></tr>`;
      return;
    }
    tbody.innerHTML = filtered.slice(0, 300).map((r) => {
      const flags = [];
      if (r.hidden) flags.push("hidden");
      if (r.readOnly) flags.push("read-only");
      if (r.symbolicLink) flags.push("symlink");
      return `
        <tr>
          <td class="mono">${escapeHtml(r.relativePath)}</td>
          <td class="mono">${escapeHtml(r.extension || "—")}</td>
          <td><span class="tag">${escapeHtml(r.detectedType)}</span></td>
          <td class="mono">${formatBytes(r.sizeBytes)}</td>
          <td class="mono">${escapeHtml(r.createdAt)}</td>
          <td class="mono">${escapeHtml(r.modifiedAt)}</td>
          <td class="mono">${escapeHtml(r.accessedAt)}</td>
          <td>${escapeHtml(flags.length ? flags.join(", ") : "normal")}</td>
        </tr>`;
    }).join("");
  }

  function renderKeywordsTable() {
    if (!appState || !appState.hasData) return;
    const q = ($("keywordFilter").value || "").trim().toLowerCase();
    const rows = [];
    for (const r of (appState.records || [])) {
      for (const m of (r.keywordMatches || [])) {
        if (!q || r.relativePath.toLowerCase().includes(q)
          || m.keyword.toLowerCase().includes(q)
          || (m.firstSnippet || "").toLowerCase().includes(q)) {
          rows.push({ path: r.relativePath, match: m });
        }
      }
    }
    const tbody = $("keywordsBody");
    if (!rows.length) {
      tbody.innerHTML = `<tr><td colspan="5" class="muted">No keyword matches found for current query/keywords.</td></tr>`;
      return;
    }
    tbody.innerHTML = rows.slice(0, 300).map(({ path, match }) => `
      <tr>
        <td class="mono">${escapeHtml(path)}</td>
        <td><span class="tag KEYWORD_HIT">${escapeHtml(match.keyword)}</span></td>
        <td class="mono">${match.hitCount}</td>
        <td class="mono">${escapeHtml((match.lineNumbers || []).join(", "))}</td>
        <td class="mono">${escapeHtml(match.firstSnippet)}</td>
      </tr>`).join("");
  }

  function renderTimelineTable() {
    if (!appState || !appState.hasData) return;
    const typeFilter = $("timelineTypeFilter").value;
    const q = ($("timelineSearchInput").value || "").trim().toLowerCase();
    const filtered = (appState.timeline || []).filter((ev) => {
      if (typeFilter !== "ALL" && ev.eventType !== typeFilter) return false;
      if (!q) return true;
      return ev.relativePath.toLowerCase().includes(q) || ev.detail.toLowerCase().includes(q);
    });
    const tbody = $("timelineBody");
    if (!filtered.length) {
      tbody.innerHTML = `<tr><td colspan="4" class="muted">No timeline events match current filters.</td></tr>`;
      return;
    }
    tbody.innerHTML = filtered.slice(0, 350).map((ev) => `
      <tr>
        <td class="mono">${escapeHtml(ev.timestamp)}</td>
        <td><span class="tag ${escapeHtml(ev.eventType)}">${escapeHtml(ev.eventType)}</span></td>
        <td class="mono">${escapeHtml(ev.relativePath)}</td>
        <td>${escapeHtml(ev.detail)}</td>
      </tr>`).join("");
  }

  function renderPerformanceSection(state) {
    const eq = state.equivalence || { equivalent: false, summary: "" };
    const banner = $("equivalenceBanner");
    banner.className = `equiv-box ${eq.equivalent ? "pass" : "fail"}`;
    banner.textContent = `[${eq.equivalent ? "PASS" : "FAIL"}] ${eq.summary}`;

    const benchmarks = state.benchmarks || [];
    $("perfDetailCards").innerHTML = benchmarks.map((b) => `
      <div class="perf-card">
        <h3>${escapeHtml(b.displayName)}</h3>
        <div class="perf-stat">${Number(b.totalMs).toFixed(2)} ms</div>
        <div class="perf-sub">Speedup: <strong>${Number(b.speedup).toFixed(2)}x</strong> · Efficiency: <strong>${Number(b.efficiencyPercent).toFixed(1)}%</strong></div>
        <div class="perf-sub">Throughput: ${Number(b.throughputMBPerSec).toFixed(2)} MB/s · ${Number(b.filesPerSec).toFixed(1)} files/s</div>
      </div>`).join("");

    $("performanceBody").innerHTML = benchmarks.map((b) => `
      <tr>
        <td>${escapeHtml(b.displayName)}</td>
        <td class="mono">${b.workerThreads}</td>
        <td class="mono">${Number(b.triageMs).toFixed(2)}</td>
        <td class="mono">${Number(b.sortMs).toFixed(2)}</td>
        <td class="mono">${Number(b.totalMs).toFixed(2)}</td>
        <td class="mono">${Number(b.speedup).toFixed(2)}x</td>
        <td class="mono">${Number(b.efficiencyPercent).toFixed(1)}%</td>
        <td class="mono">${Number(b.throughputMBPerSec).toFixed(2)} MB/s</td>
        <td class="mono">${Number(b.filesPerSec).toFixed(1)}</td>
        <td class="mono">${b.queueWaitEvents}</td>
      </tr>`).join("");
  }

  function renderReportsList(reports) {
    const box = $("reportsList");
    if (!reports.length) {
      box.innerHTML = `<div class="empty-state" style="color:#475569;border-color:#cbd5e1">No exported reports found yet. Run forensic triage to generate PDF, CSV, Markdown, and JSON artifacts.</div>`;
      return;
    }
    box.innerHTML = reports.map((r) => `
      <button class="report-item ${activeReportFile === r.name ? "active" : ""}" data-report="${escapeHtml(r.name)}">
        <div>
          <div class="mono"><strong>${escapeHtml(r.name)}</strong></div>
          <div class="muted" style="margin:2px 0 0">${formatBytes(r.sizeBytes)} · ${escapeHtml(r.modifiedAt)}</div>
        </div>
        <span>Open →</span>
      </button>`).join("");

    if (activeReportFile && reports.some((r) => r.name === activeReportFile)) {
      loadReportPreview(activeReportFile);
    } else if (!activeReportFile && reports.length) {
      loadReportPreview(reports[0].name);
    }
  }

  async function loadReportPreview(fileName) {
    activeReportFile = fileName;
    document.querySelectorAll(".report-item").forEach((el) => {
      el.classList.toggle("active", el.dataset.report === fileName);
    });
    $("reportPreviewTitle").textContent = fileName;
    const dl = $("reportDownloadLink");
    dl.href = `/api/reports/download?file=${encodeURIComponent(fileName)}`;
    dl.classList.remove("disabled");

    const container = $("reportPreviewContainer");
    if (fileName.toLowerCase().endsWith(".pdf")) {
      container.innerHTML = `<iframe class="pdf-frame" src="/api/reports/content?file=${encodeURIComponent(fileName)}" title="PDF Case Report Preview"></iframe>`;
      return;
    }

    container.innerHTML = `<pre class="report-preview" id="reportPreviewContent">Loading ${escapeHtml(fileName)}...</pre>`;
    try {
      const res = await fetch(`/api/reports/content?file=${encodeURIComponent(fileName)}`);
      const text = await res.text();
      $("reportPreviewContent").textContent = text;
    } catch (err) {
      $("reportPreviewContent").textContent = `Failed to load report: ${err.message}`;
    }
  }

  async function verifyHashViaBackend() {
    const sha = ($("verifyHashInput").value || "").trim();
    const notice = $("hashMatchNotice");
    if (!sha) {
      notice.className = "feedback-line error";
      notice.textContent = "Enter a full or prefix SHA-256 hex digest to verify.";
      return;
    }
    try {
      const data = await apiJson(`/api/hash/verify?sha256=${encodeURIComponent(sha)}`);
      if (!data.hasData) {
        notice.className = "feedback-line error";
        notice.textContent = "No triage run has completed yet.";
        return;
      }
      if (data.matched) {
        notice.className = "feedback-line";
        notice.textContent = `VERIFIED MATCH (${data.matches.length} file): ${data.matches.join(", ")}`;
        $("hashFilter").value = sha;
        renderHashingTable();
      } else {
        notice.className = "feedback-line error";
        notice.textContent = `No evidence file matched SHA-256 "${sha}".`;
      }
    } catch (err) {
      notice.className = "feedback-line error";
      notice.textContent = err.message;
    }
  }

  async function triggerRun(overrides = {}) {
    const payload = {
      targetDirectory: overrides.targetDirectory !== undefined ? overrides.targetDirectory : $("cfgTargetDir").value.trim(),
      caseId: $("cfgCaseId").value.trim(),
      examiner: $("cfgExaminer").value.trim(),
      keywords: overrides.keywords !== undefined ? overrides.keywords : $("cfgKeywords").value.trim(),
      threads: Number(overrides.threads || $("cfgThreads").value || 4),
      runs: Number(overrides.runs || $("cfgRuns").value || 2),
      warmup: $("cfgWarmup").checked
    };
    try {
      await apiJson("/api/run", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload)
      });
      startStatusPolling();
    } catch (err) {
      alert(err.message);
    }
  }

  async function generateSample(autoRun) {
    try {
      const payload = {
        fileCount: 80,
        kbPerFile: 32,
        autoRun,
        threads: Number($("cfgThreads").value || 4),
        runs: Number($("cfgRuns").value || 2),
        keywords: $("cfgKeywords").value.trim(),
        caseId: $("cfgCaseId").value.trim() || "SAMPLE-CASE-01",
        examiner: $("cfgExaminer").value.trim()
      };
      const res = await apiJson("/api/sample/generate", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload)
      });
      $("cfgTargetDir").value = res.targetDirectory;
      if (autoRun) {
        startStatusPolling();
      } else {
        await refreshState();
      }
    } catch (err) {
      alert(err.message);
    }
  }

  async function uploadFiles(fileList) {
    if (!fileList || !fileList.length) return;
    const feedback = $("uploadFeedback");
    feedback.className = "feedback-line";
    feedback.textContent = `Uploading ${fileList.length} file(s)...`;
    let uploadedCount = 0;
    try {
      for (const file of fileList) {
        await apiJson("/api/evidence/upload", {
          method: "POST",
          headers: { "X-Filename": encodeURIComponent(file.name) },
          body: file
        });
        uploadedCount++;
      }
      feedback.textContent = `Uploaded ${uploadedCount} file(s) to backend staging directory.`;
      await refreshState();
      if (appState?.paths?.uploadDirectory) {
        $("cfgTargetDir").value = appState.paths.uploadDirectory;
      }
    } catch (err) {
      feedback.className = "feedback-line error";
      feedback.textContent = `Upload error: ${err.message}`;
    }
  }

  function wireEvents() {
    document.querySelectorAll(".nav-item").forEach((btn) => {
      btn.addEventListener("click", () => switchSection(btn.dataset.section));
    });

    document.querySelectorAll("[data-jump]").forEach((btn) => {
      btn.addEventListener("click", () => switchSection(btn.dataset.jump));
    });

    $("quickRunBtn").addEventListener("click", () => triggerRun());
    $("quickSampleBtn").addEventListener("click", () => generateSample(true));
    $("generateOnlyBtn").addEventListener("click", () => generateSample(false));

    $("runConfigForm").addEventListener("submit", (e) => {
      e.preventDefault();
      triggerRun();
    });

    $("cfgThreads").addEventListener("input", () => {
      $("cfgThreads").dataset.touched = "true";
    });

    $("verifyHashBtn").addEventListener("click", verifyHashViaBackend);

    $("rerunKeywordsBtn").addEventListener("click", () => {
      const kw = $("rerunKeywordsInput").value.trim();
      $("cfgKeywords").value = kw;
      triggerRun({ keywords: kw });
    });

    $("rebenchmarkBtn").addEventListener("click", () => {
      const threads = Number($("benchThreadsInput").value || 4);
      const runs = Number($("benchRunsInput").value || 3);
      $("cfgThreads").value = threads;
      $("cfgRuns").value = runs;
      triggerRun({ threads, runs });
    });

    const dropzone = $("uploadDropzone");
    const fileInput = $("fileInput");
    $("browseFilesBtn").addEventListener("click", () => fileInput.click());
    fileInput.addEventListener("change", () => {
      uploadFiles(fileInput.files);
      fileInput.value = "";
    });
    dropzone.addEventListener("dragover", (e) => {
      e.preventDefault();
      dropzone.classList.add("dragover");
    });
    dropzone.addEventListener("dragleave", () => dropzone.classList.remove("dragover"));
    dropzone.addEventListener("drop", (e) => {
      e.preventDefault();
      dropzone.classList.remove("dragover");
      uploadFiles(e.dataTransfer.files);
    });

    $("clearUploadsBtn").addEventListener("click", async () => {
      await apiJson("/api/evidence/clear", { method: "POST" });
      $("uploadFeedback").className = "feedback-line";
      $("uploadFeedback").textContent = "Staging directory cleared.";
      await refreshState();
    });

    $("inventoryFilter").addEventListener("input", renderInventoryTable);
    $("hashFilter").addEventListener("input", renderHashingTable);
    $("metaCategoryFilter").addEventListener("change", renderMetadataTable);
    $("metaAttrFilter").addEventListener("change", renderMetadataTable);
    $("metaSearchInput").addEventListener("input", renderMetadataTable);
    $("keywordFilter").addEventListener("input", renderKeywordsTable);
    $("timelineTypeFilter").addEventListener("change", renderTimelineTable);
    $("timelineSearchInput").addEventListener("input", renderTimelineTable);

    $("hashingBody").addEventListener("click", async (e) => {
      const btn = e.target.closest("[data-copy]");
      if (!btn) return;
      try {
        await navigator.clipboard.writeText(btn.dataset.copy);
        btn.textContent = "Copied";
        setTimeout(() => { btn.textContent = "Copy"; }, 1200);
      } catch {
        btn.textContent = "Copy failed";
      }
    });

    $("reportsList").addEventListener("click", (e) => {
      const btn = e.target.closest("[data-report]");
      if (!btn) return;
      loadReportPreview(btn.dataset.report);
    });
  }

  document.addEventListener("DOMContentLoaded", () => {
    wireEvents();
    refreshState().catch((err) => {
      $("statusMessage").textContent = `Backend connection error: ${err.message}`;
    });
  });
})();
