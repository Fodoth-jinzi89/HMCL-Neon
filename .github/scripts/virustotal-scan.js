// Submits release artifacts to VirusTotal and reports what the scanners said.
//
// The public API allows 500 requests/day and 4/minute, which a single release fits in easily:
// one lookup plus, at most, one upload per artifact. Files already known to VirusTotal are only
// looked up; anything unknown is uploaded, so re-scanning an unchanged binary costs nothing.
//
// Artifacts larger than UPLOAD_LIMIT are reported as skipped: the public endpoint behind
// POST /files rejects them, and the resumable /files/upload_url flow is not implemented here.
//
// Detections are advisory and do not fail the release. Observed on 26.8-yuanli-4: the signed,
// CI-built exe still scores 8/72, the same level as the unsigned local build it replaced. Signing
// and provenance do not move these numbers; the flags come from Malwarebytes, APEX, Sophos,
// Trellix, VBA32, Varist, Fortinet and Gridinsoft heuristics reacting to an unfamiliar binary.
// A flat count is not a regression.

const API = "https://www.virustotal.com/api/v3";
const UPLOAD_LIMIT = 32 * 1024 * 1024;
const POLL_ATTEMPTS = 20;
const POLL_DELAY_MS = 15000;
const REPORT_ATTEMPTS = 10;

// Reference points for the verdict column. Without them the raw count is meaningless: jar artifacts
// structurally score higher than exes, and the upstream build hits the same heuristic families.
//
// * jar: HMCL CE 26.8 Release 2, sha256 8a91badee0e25438f9c5296bb80203870301044ed7ed6eebe9a10
//   900bc8c0611, 14 flagged by 75 engines. It overlaps us on Gen:Trojan.Heur3.LPT.By0@amrAiHlib,
//   Mal/Generic-S and W32/PossibleThreat, which are JAR-container heuristics.
// * exe: upstream HMCL 3.16.3, sha256 edbd634912954fef8c4b62d497feafb18a6a693a8dd7e7487b1815
//   5aa250d83c, 4 flagged by 72 engines. Upstream never uploaded its own 26.8 Windows artifact, so
//   this is the nearest one that exists. Note it shares APEX, Gridinsoft and VBA32 with us, and it
//   carries years of submission history that a fresh fork build does not.
const BASELINES = {
    jar: { flagged: 14, engines: 75, source: "HMCL CE 26.8 Release 2" },
    exe: { flagged: 4, engines: 72, source: "HMCL 3.16.3" },
};

// Engines retune independently and the totals differ slightly, so small gaps are noise.
const VERDICT_TOLERANCE = 2;

// HTML comment delimiting the report section on a release page. It is invisible when rendered and
// lets a re-run replace the section instead of appending a second copy.
const REPORT_MARKER = "<!-- virustotal-report -->";

/// Picks the baseline for an artifact from its extension.
function baselineFor(name) {
    const dot = name.lastIndexOf(".");
    const extension = dot < 0 ? "" : name.slice(dot + 1).toLowerCase();
    return BASELINES[extension] ?? null;
}

/// States how an artifact compares with its baseline instead of leaving a bare count to interpret.
function verdictFor(flagged, baseline) {
    if (baseline == null) {
        return "无官方基线";
    }
    const delta = flagged - baseline.flagged;
    if (Math.abs(delta) <= VERDICT_TOLERANCE) {
        return "与官方持平";
    }
    return delta > 0 ? `高于官方 ${delta}` : `低于官方 ${-delta}`;
}

/// Sleeps between analyses lookups; the public API is rate limited to 4 requests per minute.
function sleep(ms) {
    return new Promise(resolve => setTimeout(resolve, ms));
}

/// Calls the VirusTotal API and surfaces rate limiting distinctly from real failures.
async function call(apikey, path, init = {}) {
    const response = await fetch(`${API}${path}`, {
        ...init,
        headers: { "x-apikey": apikey, ...(init.headers || {}) },
    });

    if (response.status === 429) {
        throw new Error("VirusTotal rate limit reached (4 requests/minute on the public API)");
    }

    const text = await response.text();
    if (!response.ok) {
        if (response.status === 404) {
            return null;
        }
        throw new Error(`${init.method || "GET"} ${path} failed: ${response.status} ${text.slice(0, 200)}`);
    }

    return text ? JSON.parse(text) : null;
}

/// Returns the stored report for an existing file, or null when VirusTotal has never seen it.
async function lookup(apikey, sha256) {
    const body = await call(apikey, `/files/${sha256}`);
    return body?.data?.attributes ?? null;
}

/// Uploads a file for analysis and polls until the analysis reports a verdict.
///
/// The analysis completing does not mean the file report is readable yet: `last_analysis_results`
/// is still being written at that point, so the caller needs a lookup that retries.
async function upload(apikey, name, buffer) {
    const form = new FormData();
    form.append("file", new Blob([buffer]), name);

    const body = await call(apikey, "/files", { method: "POST", body: form });
    const analysisId = body?.data?.id;
    if (!analysisId) {
        throw new Error(`Upload of ${name} returned no analysis id`);
    }

    const estimatedSeconds = body.data.attributes?.["estimated_processing_time"] ?? 0;
    console.log(`  analysis ${analysisId} queued (estimated ${estimatedSeconds}s)`);

    for (let attempt = 0; attempt < POLL_ATTEMPTS; attempt++) {
        await sleep(POLL_DELAY_MS);
        const analysis = await call(apikey, `/analyses/${analysisId}`);
        const status = analysis?.data?.attributes?.status;
        if (status === "completed") {
            return;
        }
        console.log(`  status: ${status}`);
    }

    throw new Error(`Analysis of ${name} did not complete in time`);
}

/// Fetches a report, retrying while VirusTotal finishes writing the analysis results.
///
/// Right after an analysis completes the file can still answer 404 or carry an empty engine set.
async function pollReport(apikey, sha256) {
    for (let attempt = 0; attempt < REPORT_ATTEMPTS; attempt++) {
        const report = await lookup(apikey, sha256);
        if (report != null && Object.keys(report.last_analysis_results ?? {}).length > 0) {
            return report;
        }
        console.log(`  report not ready yet (attempt ${attempt + 1}/${REPORT_ATTEMPTS})`);
        await sleep(POLL_DELAY_MS);
    }
    return null;
}

/// Summarises a report into the numbers that matter for a release gate.
function summarise(report) {
    const stats = report?.last_analysis_stats ?? {};
    const engines = Object.keys(report?.last_analysis_results ?? {}).length;
    const flagged = (stats.malicious ?? 0) + (stats.suspicious ?? 0);
    const labels = [];
    for (const [engine, result] of Object.entries(report?.last_analysis_results ?? {})) {
        const category = result.category;
        if (category === "malicious" || category === "suspicious") {
            labels.push(`${engine}: ${result.result}`);
        }
    }
    return { flagged, engines, labels };
}

module.exports = async ({ core }) => {
    const apikey = process.env.VT_API_KEY;
    if (!apikey) {
        core.info("VT_API_KEY is not set; skipping VirusTotal scan.");
        return;
    }

    let entries;
    try {
        entries = JSON.parse(process.env.VT_ARTIFACTS || "[]");
    } catch (error) {
        throw new Error(`VT_ARTIFACTS is not valid JSON: ${error.message}`);
    }

    if (entries.length === 0) {
        core.info("No artifacts supplied; nothing to scan.");
        return;
    }

    const rows = [];
    for (const entry of entries) {
        const { name, sha256, path, size } = entry;
        console.log(`==> ${name}`);

        if (size > UPLOAD_LIMIT) {
            const mib = (size / 1024 / 1024).toFixed(1);
            console.log(`  skipped: ${mib} MiB exceeds the ${UPLOAD_LIMIT / 1024 / 1024} MiB upload limit`);
            rows.push(`| ${name} | skipped | — | ${mib} MiB exceeds upload limit | — |`);
            continue;
        }

        let report = await lookup(apikey, sha256);
        if (report != null && Object.keys(report.last_analysis_results ?? {}).length > 0) {
            console.log("  already analysed; reusing the stored report");
        } else {
            // Either unseen, or submitted while the previous run was still being written.
            if (report == null) {
                console.log("  not seen before; uploading");
                await upload(apikey, name, require("fs").readFileSync(path));
            } else {
                console.log("  analysis in progress; waiting for the stored report");
            }
            report = await pollReport(apikey, sha256);
        }

        if (report == null) {
            console.log("  no report available");
            rows.push(`| ${name} | unknown | — | no report | — |`);
            continue;
        }

        const { flagged, engines, labels } = summarise(report);
        const baseline = baselineFor(name);
        const verdict = verdictFor(flagged, baseline);
        console.log(`  ${flagged}/${engines} flagged — ${verdict}`);
        for (const label of labels) {
            console.log(`    - ${label}`);
        }

        const url = `https://www.virustotal.com/gui/file/${sha256}`;
        const reference = baseline == null ? "—" : `${baseline.flagged}/${baseline.engines}（${baseline.source}）`;
        rows.push(`| [${name}](${url}) | ${flagged}/${engines} | ${reference} | ${verdict} | ${labels.slice(0, 3).join("<br>") || "—"} |`);
        console.log(`  report: ${url}`);

        await core.summary?.addLink?.({ label: name, url });
    }

    const summary = [
        "### VirusTotal",
        "",
        "| Artifact | Flagged / engines | Baseline | Verdict | Detections |",
        "| --- | --- | --- | --- | --- |",
        ...rows,
        "",
        "Advisory only; detections never fail a release.",
        "",
        "- The jar baseline is the upstream HMCL CE 26.8 Release 2 artifact, which overlaps this fork",
        "  on `Gen:Trojan.Heur3.LPT.By0@amrAiHlib`, `Mal/Generic-S` and `W32/PossibleThreat`. Those are",
        "  JAR-container heuristics, not a property of this fork.",
        "- The exe baseline is upstream HMCL 3.16.3, the newest official Windows build known to",
        "  VirusTotal. It already shares APEX, Gridinsoft and VBA32 with this fork's exe, and it carries",
        "  years of submission history that a fresh fork build does not have.",
        "- Verdicts within ±" + VERDICT_TOLERANCE + " engines of the baseline read as level: engines retune",
        "  independently and the reported totals differ by a few either way.",
    ].join("\n");

    console.log(`\n${summary}`);
    await core.summary?.addHeading?.("VirusTotal");
    await core.summary?.addRaw?.(summary);
    await core.summary?.write?.();

    // The workflow appends this to the release page, so the numbers ship with the version rather
    // than living only in a workflow log nobody reads. The marker lets a re-run replace the section.
    const reportFile = process.env.VT_REPORT_FILE;
    if (reportFile) {
        require("fs").writeFileSync(reportFile, `${REPORT_MARKER}\n${summary}\n`, "utf8");
        console.log(`\nreport written to ${reportFile}`);
    }
};
