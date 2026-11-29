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
            const fileId = analysis.data.meta?.file_info?.sha256 ?? analysis.data.attributes?.sha256;
            return fileId ? lookup(apikey, fileId) : null;
        }
        console.log(`  status: ${status}`);
    }

    throw new Error(`Analysis of ${name} did not complete in time`);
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
            rows.push(`| ${name} | skipped | ${mib} MiB exceeds upload limit |`);
            continue;
        }

        let report = await lookup(apikey, sha256);
        if (report == null) {
            console.log("  not seen before; uploading");
            report = await upload(apikey, name, require("fs").readFileSync(path));
        } else {
            console.log("  already analysed; reusing the stored report");
        }

        if (report == null) {
            console.log("  no report available");
            rows.push(`| ${name} | unknown | no report |`);
            continue;
        }

        const { flagged, engines, labels } = summarise(report);
        const verdict = flagged === 0 ? "clean" : `${flagged} flagged`;
        console.log(`  ${verdict} of ${engines} engines`);
        for (const label of labels) {
            console.log(`    - ${label}`);
        }

        const url = `https://www.virustotal.com/gui/file/${sha256}`;
        rows.push(`| [${name}](${url}) | ${flagged}/${engines} | ${labels.slice(0, 3).join("<br>") || "—"} |`);
        console.log(`  report: ${url}`);

        await core.summary?.addLink?.({ label: name, url });
    }

    const summary = [
        "### VirusTotal",
        "",
        "| Artifact | Flagged / engines | Detections |",
        "| --- | --- | --- |",
        ...rows,
        "",
        "This is advisory only. A fork build has no vendor reputation, so heuristic engines flag it;",
        "see the release notes. The gate does not fail the release on detections.",
    ].join("\n");

    console.log(`\n${summary}`);
    await core.summary?.addHeading?.("VirusTotal");
    await core.summary?.addRaw?.(summary);
    await core.summary?.write?.();
};
