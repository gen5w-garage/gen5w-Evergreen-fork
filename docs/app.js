// Evergreen compatibility checker (from HMG Leafia Plus). Runs entirely in the browser.
"use strict";

const $ = (id) => document.getElementById(id);
let DB = null;
let RELEASED = {};
let lastReport = "";  // the report as a block ready to paste into an issue

const STATUS = {
  ok: ["s-ok", "Ready"],
  native: ["s-native", "Built in"],
  build: ["s-build", "Needs a build"],
  no: ["s-no", "Not possible"],
  unknown: ["s-unknown", "Unknown"],
};

const TBT_CALLS = ["updateTBTInfo", "updateTBTSubInfo", "updateTBTSubInfo2C", "updateTBTTrapInfo",
  "updateTPTurnList", "updateTPTurnListNew", "updateTPCrossroadName", "updateTPFlexibleDestinationName",
  "updateLaneInfo", "updateOperationStatus", "responseNaviAliveStatus"];
const BRIDGE_FILES = ["/system/app/HKMC_DiPO.apk", "/system/app/HKMC_DiPO.odex",
  "/system/app/Iap2ServerApp.apk", "/system/app/Iap2ServerApp.odex"];

function parse(text) {
  const r = { props: {}, pkgs: [], files: {}, code: {}, results: {}, notes: {}, spots: [], api: {}, perm: {}, features: [], valid: false };
  for (const raw of text.split(/\r?\n/)) {
    const line = raw.trim();
    if (!line || line.startsWith("#")) continue;
    if (line.startsWith("leafia-report")) { r.valid = true; continue; }
    let m;
    if ((m = line.match(/^prop ([^=]+)=(.*)$/))) r.props[m[1]] = m[2];
    else if ((m = line.match(/^pkg (\S+)/))) r.pkgs.push(m[1]);
    else if ((m = line.match(/^file (\S+) (?:md5=([0-9a-f]{32})|missing)/))) r.files[m[1]] = m[2] || null;
    else if ((m = line.match(/^code (\S+) (?:md5=([0-9a-f]{32})|none)/))) r.code[m[1]] = m[2] || null;
    else if ((m = line.match(/^RESULT (\S+) status=(\S+)(?:.* md5=([0-9a-f]{32}))?/))) r.results[m[1]] = { status: m[2], md5: m[3] || null };
    else if ((m = line.match(/^NATIVE_NOTE (\S+) (.*)$/))) r.notes[m[1]] = m[2];
    else if (line.startsWith("SPOT ")) r.spots.push(line);
    else if ((m = line.match(/^api (\S+)=([01])/))) r.api[m[1]] = m[2] === "1";
    else if ((m = line.match(/^permfile (\S+)=([01])/))) r.perm[m[1]] = m[2] === "1";
    else if ((m = line.match(/^feature (.+)$/))) r.features.push(m[1].trim());
    else if ((m = line.match(/^wificlient (on|off|unknown)/))) r.wificlient = m[1];
  }
  return r;
}

function findVariant(r) {
  const product = r.props["ro.build.product"] || "";
  return DB.variants.find((v) => [].concat(v.product_prefix).some((p) => product.startsWith(p))) || null;
}

// a file matches when it is the stock one, or what our package installs on this car
// (an app we rebuilt gets its .odex written on the unit, so then any .odex goes)
// (released.json: what each tagged release installed, so a unit on an older release counts too)
function isBuilt(r, v, f) {
  if (!v) return false;
  const rel = RELEASED.cars && RELEASED.cars[v.id];
  return !!((v.built && v.built[f] && v.built[f].includes(r.files[f]))
    || (rel && rel[f] && rel[f].includes(r.files[f])));
}
function filesMatch(r, v, list) {
  if (!v) return false;
  return list.every((f) => (v.stock[f] && r.files[f] === v.stock[f]) || isBuilt(r, v, f)
    || (f.endsWith(".odex") && isBuilt(r, v, f.replace(/\.odex$/, ".apk"))));
}
// the universal build: a car with no build of its own whose projection apps run code
// we have patches for (the kit's "code" lines: the dex inside each stock odex)
function universalMatch(r) {
  const u = DB.universal;
  if (!u || !Object.keys(r.code).length) return false;
  return Object.entries(u.code).every(([f, list]) => list.includes(r.code[f]))
    && Object.entries(u.files).every(([f, list]) => list.includes(r.files[f]));
}
function leafiaInstalled(r, v) {
  if (!v) return false;
  const files = new Set(Object.keys(v.built || {}).concat(Object.keys((RELEASED.cars && RELEASED.cars[v.id]) || {})));
  return [...files].some((f) => isBuilt(r, v, f));
}

function recipeState(r, id) {
  const res = r.results[id];
  if (!res) return "unknown";
  return { PATCHABLE: "ok", APPLIED: "ok", NATIVE: "native", MISMATCH: "build", MISSING: "no" }[res.status] || "unknown";
}

function verdict(r) {
  const v = findVariant(r);
  const parts = [];
  const hasWifi = r.features.includes("com.hkmc.software.wifi.module");

  parts.push({ name: "Wireless projection (car hotspot)", state: hasWifi ? "ok" : "no",
    why: hasWifi ? "Wi-Fi module present. The package enables the wireless CarPlay/AA feature flags for your region folder ("
      + (r.props["ro.mobis.onebindir"] || "unknown") + ")." : "No Wi-Fi module reported, so wireless projection is not possible on this unit." });

  parts.push({ name: "Wireless Android Auto", state: hasWifi ? "ok" : "no",
    why: hasWifi ? "Uses the stock Android Auto app plus the wireless feature flags. Calls still go over Bluetooth, as on every Android Auto car." : "Needs a Wi-Fi module." });

  const core = recipeState(r, "carplay-core-wifi");
  parts.push({ name: "CarPlay Wi-Fi sessions", state: core,
    why: { ok: "The Wi-Fi session patch fits this firmware byte for byte.", native: "This firmware already accepts Wi-Fi CarPlay sessions (" + (r.notes["carplay-core-wifi"] || "known build") + ").",
      build: "This library differs at the patch spot, so it needs analysis.", no: "libCarPlayCore.so was not found.", unknown: "Not in this report." }[core] });

  const aud = recipeState(r, "carplay-audio-formats");
  const conv = recipeState(r, "carplay-utils-converter");
  // a codec counts as missing only when the report says so (older reports did not list them)
  const codecs = !["/system/lib/libstagefright_soft_aacdec.so", "/system/lib/libopus.so"].some((f) => f in r.files && r.files[f] === null);
  let audioState, audioWhy;
  if (aud === "ok" && (conv === "native" || (conv === "ok" && codecs))) {
    audioState = "ok";
    audioWhy = "The audio-format patch fits. " + (conv === "native" ? "This firmware has its own AAC/Opus converters." : "AAC and Opus are decoded with the head unit's own codecs.");
  } else if (aud === "ok" && conv === "ok" && !codecs) {
    audioState = "build"; audioWhy = "The patches fit, but the AAC or Opus codec library is missing on this unit.";
  } else if (aud === "unknown" && conv === "unknown") {
    audioState = "unknown"; audioWhy = "Not in this report.";
  } else {
    audioState = aud === "no" || conv === "no" ? "no" : "build";
    audioWhy = "Audio-format patch: " + (r.results["carplay-audio-formats"]?.status || "?") + ", converter: " + (r.results["carplay-utils-converter"]?.status || "?") + ".";
  }
  parts.push({ name: "CarPlay wireless audio", state: audioState, why: audioWhy });

  const built = v && (v.status === "supported" || v.status === "testing");
  const tested = v && v.status === "supported";
  const uni = !v && universalMatch(r);
  const bridgeOk = filesMatch(r, v, BRIDGE_FILES);
  parts.push({ name: "CarPlay Bluetooth bridge", state: (bridgeOk && built) || uni ? "ok" : "build",
    why: uni ? "No build for this car yet, but its CarPlay apps run the same code as cars we support, so the universal build fits; it hasn't been tried on this model yet."
      : bridgeOk && built ? (tested ? "A tested build exists for these exact CarPlay apps." : "A build exists for these exact CarPlay apps; it hasn't been tried on a real car yet.") : "The CarPlay apps on this unit have no build yet. Sharing your report helps get one made." });

  const apiKnown = TBT_CALLS.some((c) => c in r.api);
  const apiMissing = TBT_CALLS.filter((c) => r.api[c] === false);
  const tbtFiles = Object.keys(v ? v.stock : {});
  let tbtState, tbtWhy;
  if (!apiKnown) { tbtState = "unknown"; tbtWhy = "Not in this report."; }
  else if (apiMissing.length) { tbtState = "no"; tbtWhy = "This firmware lacks cluster calls turn-by-turn needs: " + apiMissing.join(", ") + ". The package refuses to install it here."; }
  else if (uni) { tbtState = "ok"; tbtWhy = "Cluster API present, and the navigation/projection apps run the same code as cars we support, so the universal build fits (not yet tried on this model)."; }
  else if (filesMatch(r, v, tbtFiles) && built) { tbtState = "ok"; tbtWhy = "Cluster API present and a " + (tested ? "tested build" : "build (not yet tried on a real car)") + " exists. No HUD? That's fine; the HUD frames just go unused."; }
  else { tbtState = "build"; tbtWhy = "Cluster API present, but these navigation/projection apps have no build yet."; }
  parts.push({ name: "Turn-by-turn on cluster / HUD", state: tbtState, why: tbtWhy });

  const allGood = parts.every((p) => p.state === "ok" || p.state === "native");
  // after allGood: a setting the owner can change, not a reason the car can't be supported
  if (r.wificlient === "on") parts.push({ name: "Wi-Fi client", state: "build",
    why: "Wi-Fi is on. It shares the Wi-Fi chip with the hotspot wireless CarPlay and Android Auto use, and can make them drop every minute or two. If that happens, turn Wi-Fi off in the head unit's Wi-Fi settings." });
  let overall;
  if (!r.valid) overall = ["no", "This doesn't look like a Leafia kit report."];
  else if (!v && /\.KOR\./.test(r.props["ro.build.product"] || "")) overall = ["unknown", "Korean head unit: only one Korean car (the EV6) has shown working Wi-Fi so far. Every other Korean unit checked so far has had no Wi-Fi hardware, which wireless CarPlay and Android Auto need. Please share your report anyway; if this unit has a working Wi-Fi chip, that changes things."];
  else if (allGood && leafiaInstalled(r, v)) overall = ["ok", "Evergreen (or HMG Leafia Plus) is already installed on this unit, with its build for the " + v.name + "."];
  else if (v && !(r.props["ro.build.product"] || "").endsWith(v.firmware)) overall = ["build", "This head unit runs firmware "
    + (r.props["ro.build.product"] || "?").split(".").pop() + ". We only support each car's newest firmware (" + v.firmware.split(".").pop()
    + " for the " + v.name + "): update the head unit's software, then check again. Until then, the package installs wireless Android Auto (basic mode)."];
  else if (v && v.status === "no-wifi") overall = ["no", "This head unit has no working Wi-Fi hardware, so wireless CarPlay and Android Auto aren't possible. Wired CarPlay and Android Auto still work."];
  else if (allGood && v && v.status === "supported") overall = ["ok", "Supported: install the Wireless CarPlay and Android Auto package."];
  else if (allGood && uni) overall = ["ok", "Universal build: there's no build made for this car yet, but its projection apps run the same code as cars Evergreen supports, so the package installs the full build (wireless CarPlay, turn-by-turn). Nobody has tried it on this model yet: please share your report and how it goes. Uninstall puts everything back to stock."];
  else if (allGood && v && v.status === "testing") overall = ["ok", "Build ready, awaiting its first real-car test. You can install the package; uninstall puts everything back to stock."];
  else if (v && v.status === "in-progress") overall = ["build", "Support for " + v.name + " is in progress. Share your report to help."];
  else if (!hasWifi) overall = ["no", "This unit has no Wi-Fi module, so wireless projection isn't possible."];
  else overall = ["build", "Basic support: the package installs wireless Android Auto on this unit now. Turn-by-turn and wireless CarPlay need a build for it: share your report (the installer also saves one to the USB drive)."];
  return { v, parts, overall };
}

function chip(state) {
  const [cls, label] = STATUS[state] || STATUS.unknown;
  const el = document.createElement("span");
  el.className = "chip " + cls; el.textContent = label;
  return el;
}

function render(text) {
  const r = parse(text);
  const { v, parts, overall } = verdict(r);
  $("result").classList.remove("hidden");
  $("carTitle").textContent = v ? v.name + " (" + v.region + ")" : "Unrecognised head unit";
  const facts = [["Firmware", r.props["ro.build.product"] || "?"], ["Device", r.props["ro.product.device"] || "?"],
    ["Chip", r.props["ro.board.platform"] || r.props["ro.hardware"] || "?"], ["Region folder", r.props["ro.mobis.onebindir"] || "?"]];
  const cf = $("carFacts"); cf.textContent = "";
  for (const [k, val] of facts) {
    const d = document.createElement("div"), s = document.createElement("span"), b = document.createElement("b");
    s.textContent = k; b.textContent = val; d.append(s, b); cf.append(d);
  }
  const ov = $("overall");
  ov.className = "overall " + STATUS[overall[0]][0]; ov.textContent = overall[1];
  const tb = $("parts"); tb.textContent = "";
  for (const p of parts) {
    const tr = document.createElement("tr"), a = document.createElement("td"), b = document.createElement("td");
    a.textContent = p.name;
    const why = document.createElement("small"); why.textContent = p.why;
    b.append(chip(p.state), why);
    tr.append(a, b); tb.append(tr);
  }
  const summary = parts.map((p) => "- " + p.name + ": " + (STATUS[p.state] || STATUS.unknown)[1]).join("\n");
  const title = "Report: " + (r.props["ro.build.product"] || "unknown head unit");
  lastReport = "<details><summary>LEAFIA-REPORT.txt</summary>\n\n```\n" + text.trim() + "\n```\n</details>\n";
  let body = "**Verdict:** " + overall[1] + "\n\n" + summary + "\n\n" + lastReport;
  const base = "https://github.com/" + DB.repo + "/issues/new?title=" + encodeURIComponent(title) + "&body=";
  // A long issue link can fail when the visitor isn't signed in to GitHub: the link goes
  // through the sign-in page, which drops it or errors ("internal server error", #19), so a
  // long report goes on the clipboard (Share copies it) and the link stays short.
  if ((base + encodeURIComponent(body)).length > 4500) {
    body = "**Verdict:** " + overall[1] + "\n\n" + summary + "\n\n**Report:** paste it below this line (Share copied it; or press Copy report on the compatibility page).\n\n";
  }
  $("share").href = base + encodeURIComponent(body);
  $("result").scrollIntoView({ behavior: "smooth", block: "start" });
}

// one table: the cars we have a build for, then the ones we'd like to add
const STATUS_ORDER = { supported: 0, testing: 1, "in-progress": 2, "no-wifi": 3 };
const STATUS_CHIP = { supported: ["ok", "Supported"], testing: ["ok", "Testing"], "in-progress": ["build", "In progress"],
  "no-wifi": ["no", "No Wi-Fi"], priority: ["build", "Wanted · Priority"], wanted: ["unknown", "Wanted"] };

function renderCars(wanted) {
  const tb = $("cars"); tb.textContent = "";
  const rows = DB.variants.slice().sort((a, b) => (STATUS_ORDER[a.status] ?? 9) - (STATUS_ORDER[b.status] ?? 9)).map((v) => ({
    car: v.name, sub: "", years: v.years || "–", regions: v.region, firmware: v.firmware.split(".").pop(),
    status: v.status, notes: v.notes || (v.verified || []).join("; ") }));
  if (wanted) {
    if (wanted.scope) $("wantedScope").textContent = wanted.scope;
    const cars = wanted.cars.slice().sort((a, b) => (b.priority ? 1 : 0) - (a.priority ? 1 : 0));
    for (const c of cars) rows.push({ car: c.brand + " " + c.model, sub: [(c.variants || []).join(", "), c.note].filter(Boolean).join(" · "),
      years: c.years || "–", regions: c.regions.join(", "), firmware: c.firmware, status: c.priority ? "priority" : "wanted",
      notes: c.notes || "Wireless Android Auto installs now (basic mode). Turn-by-turn and wireless CarPlay need one owner's report." });
  }
  for (const r of rows) {
    const tr = document.createElement("tr");
    const car = document.createElement("td"); car.textContent = r.car;
    if (r.sub) { const n = document.createElement("small"); n.textContent = r.sub; car.append(document.createElement("br"), n); }
    tr.append(car);
    for (const [label, t] of [["Years", r.years], ["Regions", r.regions], ["Firmware", r.firmware]]) {
      const td = document.createElement("td"); td.textContent = t; td.dataset.label = label; tr.append(td);
    }
    const st = document.createElement("td");
    const [state, label] = STATUS_CHIP[r.status] || ["unknown", r.status];
    st.append(chip(state)); st.lastChild.textContent = label;
    const notes = document.createElement("td"); notes.textContent = r.notes;
    tr.append(st, notes); tb.append(tr);
  }
}

function readFile(f) { const fr = new FileReader(); fr.onload = () => render(String(fr.result)); fr.readAsText(f); }

async function init() {
  DB = await (await fetch("data/compat.json")).json();
  try { RELEASED = await (await fetch("data/released.json")).json(); } catch (e) { /* optional */ }
  let wanted = null;
  try { wanted = await (await fetch("data/wanted.json")).json(); } catch (e) { /* the wanted list is optional */ }
  renderCars(wanted);
  const drop = $("drop");
  ["dragenter", "dragover"].forEach((e) => drop.addEventListener(e, (ev) => { ev.preventDefault(); drop.classList.add("over"); }));
  ["dragleave", "drop"].forEach((e) => drop.addEventListener(e, (ev) => { ev.preventDefault(); drop.classList.remove("over"); }));
  drop.addEventListener("drop", (ev) => { const f = ev.dataTransfer.files[0]; if (f) readFile(f); });
  $("file").addEventListener("change", (ev) => { const f = ev.target.files[0]; if (f) readFile(f); });
  $("pasteBtn").addEventListener("click", () => { const t = $("paste").value; if (t.trim()) render(t); });
  document.querySelectorAll("[data-sample]").forEach((b) => b.addEventListener("click", async () => {
    render(await (await fetch(b.dataset.sample)).text());
  }));
  // Share: put the report on the clipboard too, for the short link's paste step
  $("share").addEventListener("click", () => {
    try { navigator.clipboard.writeText(lastReport).catch(() => {}); } catch (e) { /* no clipboard: Copy report is there */ }
  });
  $("copy").addEventListener("click", async () => {
    try { await navigator.clipboard.writeText(lastReport); $("copy").textContent = "Copied"; }
    catch (e) { $("copy").textContent = "Copy failed"; }
    setTimeout(() => { $("copy").textContent = "Copy report"; }, 1500);
  });
}
init();
