// ============ BlackStrings ultimate.js - ALL IN ONE ============
// Merged from: 3000 (main) + 4000 (spotify V3) + 4002 (suggest) + 5001 (yt search) + 7000 (download)
// Run: node ultimate.js  |  Port: 8000 (or PORT env)
// Routes:
//   Main (3000):  /  /health  /playlist  /search  /audio  /prefetch  /play
//   Spotify V3:   /s2  /s2/health  /s2/playlist
//   Suggest:      /s3  /s3/health  /suggest
//   YT Search:    /s4  /s4/health  /yt
//   Download:     /s5  /s5/health  /download  /list
//   ( /suggest, /yt, /download, /list were unique so kept at root )

const express = require("express");
const { exec } = require("child_process");
const fs = require("fs");
const path = require("path");
const app = express();
const PORT = process.env.PORT || 8000;

app.use((req, res, next) => {
  res.header("Access-Control-Allow-Origin", "*");
  res.header("Access-Control-Allow-Headers", "*");
  res.header("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
  if (req.method === "OPTIONS") return res.sendStatus(200);
  next();
});
app.use(express.json());

// ---------- Shared helpers ----------
function run(cmd, timeout = 15000) {
  return new Promise((resolve) => {
    exec(cmd, { maxBuffer: 1024 * 1024 * 5, timeout }, (err, stdout) => {
      if (err) return resolve({ ok: false, err: err.message, out: stdout || "" });
      resolve({ ok: true, out: stdout || "" });
    });
  });
}
function esc(s) { return String(s).replace(/"/g, "").replace(/`/g, "").replace(/\$/g, ""); }

// ============================================================
// SERVER 1 - MAIN 3000 - Spotify names + Search + Audio + Play
// ============================================================
let audioCache = {};
let searchCache = {};
let playlistCache = {};

app.get("/", (req, res) => res.json({ ok: true, app: "BlackStrings", mode: "STREAM ONLY - NO DOWNLOAD", endpoints: ["/playlist?url=", "/search?q=&page=&limit=", "/audio?id=", "/play?q=", "/prefetch?ids=", "/s2/playlist?url=", "/suggest?q=", "/yt?q=", "/download?id=&title=", "/list"] }));
app.get("/health", (req, res) => res.json({ ok: true, audioCached: Object.keys(audioCache).length, searchCached: Object.keys(searchCache).length }));

app.get("/playlist", async (req, res) => {
  try {
    let url = req.query.url || "";
    let m = url.match(/playlist\/([a-zA-Z0-9]+)/);
    if (!m) return res.json({ ok: false, error: "Invalid Spotify link" });
    let pid = m[1];
    if (playlistCache[pid]) return res.json({ ...playlistCache[pid], cached: true });
    let tracks = [];
    let name = "Spotify Playlist";
    try {
      let cmd = `yt-dlp --flat-playlist --dump-json --no-playlist --skip-download --quiet "https://open.spotify.com/playlist/${pid}" 2>/dev/null`;
      let r = await run(cmd, 20000);
      if (r.ok && r.out.trim()) {
        for (let line of r.out.trim().split("\n")) {
          if (!line.trim().startsWith("{")) continue;
          try {
            let j = JSON.parse(line);
            let title = j.title || j.track || "";
            let artist = j.artist || j.uploader || (j.artists ? j.artists.join(", ") : "") || "Unknown";
            if (title.includes(" - ") && artist === "Unknown") { let p = title.split(" - "); title = p[0].trim(); artist = p.slice(1).join(" - ").trim(); }
            if (!title || title.length < 2) continue;
            if (title.toLowerCase().includes("spotify")) continue;
            tracks.push({ title: title.trim(), artist: artist.trim(), search: title.trim() + " " + artist.trim() });
          } catch (e) {}
        }
      }
      console.log("Method1 yt-dlp got:", tracks.length);
    } catch (e) {}
    if (tracks.length === 0) {
      try {
        let html = await fetch("https://open.spotify.com/embed/playlist/" + pid, { headers: { "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0 Safari/537.36" } }).then(r => r.text());
        console.log("Embed HTML len:", html.length);
        let nm = html.match(/<title>([^<]+)<\/title>/);
        if (nm) name = nm[1].replace(" | Spotify", "").trim();
        let re = /"name"\s*:\s*"((?:[^"\\]|\\.)+)"\s*,\s*"artists"\s*:\s*\[\s*\{\s*"name"\s*:\s*"((?:[^"\\]|\\.)+)"/g;
        let seen = new Set(); let mm;
        while ((mm = re.exec(html)) !== null && tracks.length < 300) {
          let title = mm[1].replace(/\\/g, "").trim(); let artist = mm[2].replace(/\\/g, "").trim();
          if (!title || !artist) continue; if (title.length < 2 || title.length > 120) continue;
          if (title.toLowerCase() === name.toLowerCase()) continue;
          let key = title.toLowerCase() + "|" + artist.toLowerCase(); if (seen.has(key)) continue; seen.add(key);
          tracks.push({ title, artist, search: title + " " + artist });
        }
        console.log("Method2 embed got:", tracks.length);
        if (tracks.length === 0) {
          let allNames = [...html.matchAll(/"name":"((?:[^"\\]|\\.)+)"/g)].map(x => x[1].replace(/\\/g, ""));
          for (let i = 1; i + 1 < allNames.length; i += 2) {
            let title = allNames[i]?.trim(); let artist = allNames[i+1]?.trim();
            if (!title || !artist) continue; if (title.length < 2) continue;
            tracks.push({ title, artist, search: title + " " + artist });
            if (tracks.length >= 200) break;
          }
        }
      } catch (e) {}
    }
    if (tracks.length === 0) {
      try {
        let html2 = await fetch("https://open.spotify.com/playlist/" + pid, { headers: { "User-Agent": "Mozilla/5.0" } }).then(r => r.text());
        let re3 = /"name"\s*:\s*"((?:[^"\\]|\\.)+)"[^}]{0,200}?"artists"/g; let seen3 = new Set(); let mm3;
        while ((mm3 = re3.exec(html2)) !== null && tracks.length < 200) {
          let title = mm3[1].replace(/\\/g, "").trim(); if (!title || title.length < 2) continue;
          if (seen3.has(title.toLowerCase())) continue; seen3.add(title.toLowerCase());
          tracks.push({ title, artist: "Unknown", search: title });
        }
      } catch (e) {}
    }
    if (tracks.length === 0) return res.json({ ok: false, error: "0 songs - Playlist is PRIVATE. Make it PUBLIC: Spotify App > Playlist > 3 dots > Make Public. ID: " + pid });
    let final = []; let seenF = new Set();
    for (let t of tracks) { let k = t.title.toLowerCase() + "|" + t.artist.toLowerCase(); if (seenF.has(k)) continue; seenF.add(k); final.push(t); }
    let out = { ok: true, id: pid, name, count: final.length, tracks: final, note: "Spotify = Names Only" };
    playlistCache[pid] = out;
    res.json(out);
  } catch (e) { res.json({ ok: false, error: e.message }); }
});

app.get("/search", async (req, res) => {
  try {
    let q = req.query.q || "";
    let page = parseInt(req.query.page || "1");
    let limit = parseInt(req.query.limit || "15");
    if (!q) return res.json({ ok: false, error: "no query" });
    if (limit > 100) limit = 100; if (page < 1) page = 1;
    let cacheKey = q.toLowerCase();
    let all = null;
    if (searchCache[cacheKey] && searchCache[cacheKey].length > 0) { all = searchCache[cacheKey]; }
    else {
      let need = Math.min(Math.max(limit * page, 15), 100);
      let cmd = `yt-dlp "ytsearch${need}:${esc(q)}" --flat-playlist --dump-json --no-playlist --skip-download --no-warnings --quiet 2>/dev/null`;
      let r = await run(cmd, 15000);
      if (!r.ok) return res.json({ ok: false, error: "Search failed - try again" });
      all = []; let seen = new Set();
      for (let line of r.out.trim().split("\n")) {
        if (!line.trim().startsWith("{")) continue;
        try {
          let j = JSON.parse(line); let id = j.id;
          if (!id || id.length !== 11) continue; if (seen.has(id)) continue; seen.add(id);
          let title = j.title || q; let dur = j.duration || 0;
          if ((j.url || "").includes("/shorts/")) continue;
          if (title.toLowerCase().includes("#shorts") && dur < 70) continue;
          if (dur > 0 && dur < 30) continue;
          all.push({ id, title, thumb: j.thumbnail || `https://i.ytimg.com/vi/${id}/hqdefault.jpg`, url: `https://www.youtube.com/watch?v=${id}`, duration: dur, type: "VIDEO" });
        } catch (e) {}
      }
      searchCache[cacheKey] = all;
      setTimeout(() => { delete searchCache[cacheKey]; }, 10 * 60 * 1000);
    }
    let start = (page - 1) * limit; let end = start + limit; let chunk = all.slice(start, end);
    res.json({ ok: true, query: q, page, limit, count: chunk.length, totalFound: all.length, hasMore: end < all.length, nextPage: end < all.length ? page + 1 : null, results: chunk, note: "Chunk - No Shorts" });
  } catch (e) { res.json({ ok: false, error: e.message }); }
});

app.get("/audio", async (req, res) => {
  try {
    let id = req.query.id || "";
    if (!id || id.length !== 11) return res.json({ ok: false, error: "Invalid video id" });
    if (audioCache[id]) return res.json({ ok: true, id, audioUrl: audioCache[id], quality: "BEST - Cached - Instant", cached: true });
    let videoUrl = `https://www.youtube.com/watch?v=${id}`;
    let cmd = `yt-dlp -g -f "251/140/bestaudio/best" --no-playlist --no-warnings --quiet "${videoUrl}"`;
    let r = await run(cmd, 10000);
    if (!r.ok || !r.out.trim().startsWith("http")) {
      let r2 = await run(`yt-dlp -g -f "bestaudio/best" --no-playlist --quiet "${videoUrl}"`, 10000);
      if (!r2.ok || !r2.out.trim().startsWith("http")) return res.json({ ok: false, error: "Audio failed" });
      r = r2;
    }
    let audioUrl = r.out.trim().split("\n")[0];
    audioCache[id] = audioUrl;
    setTimeout(() => { delete audioCache[id]; }, 5 * 60 * 60 * 1000);
    res.json({ ok: true, id, audioUrl, quality: "BEST - Opus 251 - Stream Only", cached: false });
  } catch (e) { res.json({ ok: false, error: e.message }); }
});

app.get("/prefetch", async (req, res) => {
  try {
    let ids = (req.query.ids || "").split(",").filter(x => x.length === 11);
    let done = [];
    await Promise.all(ids.map(async (id) => {
      if (audioCache[id]) { done.push(id); return; }
      let r = await run(`yt-dlp -g -f "251/140/bestaudio/best" --no-playlist --quiet "https://www.youtube.com/watch?v=${id}"`, 10000);
      if (r.ok && r.out.trim().startsWith("http")) { audioCache[id] = r.out.trim().split("\n")[0]; done.push(id); }
    }));
    res.json({ ok: true, prefetched: done, totalCached: Object.keys(audioCache).length });
  } catch (e) { res.json({ ok: false, error: e.message }); }
});

app.get("/play", async (req, res) => {
  try {
    let q = req.query.q || "";
    if (!q) return res.json({ ok: false, error: "no query" });
    let cacheKey = q.toLowerCase();
    let topId = null, topTitle = q, topThumb = "";
    if (searchCache[cacheKey] && searchCache[cacheKey][0]) { topId = searchCache[cacheKey][0].id; topTitle = searchCache[cacheKey][0].title; topThumb = searchCache[cacheKey][0].thumb; }
    else {
      let cmd = `yt-dlp "ytsearch5:${esc(q)}" --flat-playlist --dump-json --no-playlist --skip-download --quiet 2>/dev/null`;
      let r = await run(cmd, 12000);
      if (!r.ok) return res.json({ ok: false, error: "Search failed" });
      let best = null, bestScore = -1;
      for (let line of r.out.trim().split("\n")) {
        if (!line.trim().startsWith("{")) continue;
        try {
          let j = JSON.parse(line); let id = j.id; if (!id || id.length !== 11) continue;
          let t = (j.title || "").toLowerCase(); let qq = q.toLowerCase();
          let words = qq.split(" ").filter(w => w.length > 2); let m = words.filter(w => t.includes(w)).length;
          let sc = words.length ? m / words.length : 0;
          if (t.includes("shorts")) sc -= 1; if (t.includes("live")) sc -= 0.2; if (t.includes("remix")) sc -= 0.2;
          if (sc > bestScore) { bestScore = sc; best = j; }
        } catch (e) {}
      }
      if (!best) return res.json({ ok: false, error: "Not found" });
      topId = best.id; topTitle = best.title; topThumb = best.thumbnail || `https://i.ytimg.com/vi/${topId}/hqdefault.jpg`;
    }
    if (!topId) return res.json({ ok: false, error: "Not found" });
    if (audioCache[topId]) return res.json({ ok: true, query: q, id: topId, title: topTitle, thumb: topThumb, audioUrl: audioCache[topId], cached: true, quality: "BEST - Instant" });
    let r2 = await run(`yt-dlp -g -f "251/140/bestaudio/best" --no-playlist --quiet "https://www.youtube.com/watch?v=${topId}"`, 10000);
    if (!r2.ok) return res.json({ ok: false, error: "Audio failed" });
    let audioUrl = r2.out.trim().split("\n")[0];
    audioCache[topId] = audioUrl;
    res.json({ ok: true, query: q, id: topId, title: topTitle, thumb: topThumb, audioUrl, cached: false, quality: "BEST - Opus 251 - Stream Only" });
  } catch (e) { res.json({ ok: false, error: e.message }); }
});

// ============================================================
// SERVER 2 - SPOTIFY PERMANENT V3 (4000) -> /s2/*
// ============================================================
let playlistCache2 = {};

async function getTrack(id) {
  try {
    let h = await fetch(`https://open.spotify.com/embed/track/${id}`, { headers: { "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0 Safari/537.36", "Referer": "https://open.spotify.com/" } }).then(r => r.text());
    let nd = h.match(/<script id="__NEXT_DATA__"[^>]*>([\s\S]*?)<\/script>/);
    if (!nd) return null;
    let j = JSON.parse(nd[1]);
    let e = j?.props?.pageProps?.state?.data?.entity;
    if (!e || !e.name) return null;
    let title = e.name.trim();
    let artist = (e.artists || []).map(a => a.name).join(", ") || "Unknown";
    return { title, artist, search: title + " " + artist };
  } catch (e) { return null; }
}
async function getTracksBatch(ids) {
  let out = [];
  for (let i = 0; i < ids.length; i += 10) {
    let chunk = ids.slice(i, i + 10);
    let results = await Promise.all(chunk.map(id => getTrack(id)));
    for (let r of results) if (r) out.push(r);
    console.log(`Tracks ${i}-${i + chunk.length} done: ${out.length}/${ids.length}`);
  }
  return out;
}

app.get("/s2", (req, res) => res.json({ ok: true, app: "BlackStrings Spotify PERMANENT V3", port: 4000 }));
app.get("/s2/health", (req, res) => res.json({ ok: true, port: 4000 }));
app.get("/s2/playlist", async (req, res) => {
  try {
    let url = req.query.url || "";
    let m = url.match(/playlist\/([a-zA-Z0-9]+)/);
    if (!m) return res.json({ ok: false, error: "Invalid Spotify link" });
    let pid = m[1];
    if (playlistCache2[pid]) return res.json({ ...playlistCache2[pid], cached: true });
    let html = ""; let name = "Spotify Playlist"; let token = "";
    try {
      html = await fetch("https://open.spotify.com/embed/playlist/" + pid, { headers: { "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0 Safari/537.36", "Referer": "https://open.spotify.com/" } }).then(r => r.text());
      let nm = html.match(/<title>([^<]+)<\/title>/);
      if (nm) name = nm[1].replace(" | Spotify", "").trim();
      let tm = html.match(/"accessToken"\s*:\s*"([^"]+)"/);
      if (tm) token = tm[1];
      console.log("Embed len:", html.length, "Token:", token ? "YES" : "NO", "Name:", name);
    } catch (e) {}
    if (!token) return res.json({ ok: false, error: "No token - try again" });
    let ids = [];
    try {
      let j = await fetch(`https://spclient.wg.spotify.com/playlist/v2/playlist/${pid}`, { headers: { "Authorization": "Bearer " + token, "Accept": "application/json", "User-Agent": "Mozilla/5.0" } }).then(r => r.json());
      let items = j?.contents?.items || [];
      console.log("Spclient items:", items.length);
      for (let it of items) {
        let id = (it.uri || "").split(":").pop();
        if (id && id.length === 22) ids.push(id);
      }
      console.log("IDs got:", ids.length);
    } catch (e) { console.log("Spclient err", e.message); }
    if (ids.length === 0) return res.json({ ok: false, error: "0 IDs - Playlist maybe private" });
    let tracks = await getTracksBatch(ids);
    console.log("FINAL tracks:", tracks.length);
    if (tracks.length === 0) return res.json({ ok: false, error: "0 songs - Try again" });
    let final = []; let seen = new Set();
    for (let t of tracks) { let k = t.title.toLowerCase() + "|" + t.artist.toLowerCase(); if (seen.has(k)) continue; seen.add(k); final.push(t); }
    let out = { ok: true, id: pid, name, count: final.length, tracks: final, note: "Spotify = Names Only - PERMANENT V3" };
    playlistCache2[pid] = out;
    res.json(out);
  } catch (e) { res.json({ ok: false, error: e.message }); }
});

// ============================================================
// SERVER 3 - YT SUGGEST V3 MUSIC ONLY (4002) -> /s3/* + /suggest
// ============================================================
let suggestCache = {};
function getSuggestCache(k) { let c = suggestCache[k]; if (c && Date.now() - c.t < 60000) return c.data; return null; }
function setSuggestCache(k, d) { suggestCache[k] = { t: Date.now(), data: d }; }
const BLOCK = ["how to","how to make","news","live","cricket","football","funny","comedy","vlog","movie","trailer","game","gameplay","minecraft","free fire","pubg","politics","cooking","recipe","tutorial","exam","class","learn","prank","challenge","unboxing","review","iphone","android","hack","mod apk","cracked","18+","sex","xxx","fight","war","election","weather","horoscope","astrology","gaming","roast","meme","cartoon","episode","serial","big boss","news today"];
const MUSIC_HINT = ["song","music","lyrics","singer","album","audio","jukebox","lofi","remix","cover","unplugged","live concert","official video"];
function isUnwanted(s) {
  let low = s.toLowerCase();
  for (let b of BLOCK) { if (low.includes(b)) return true; }
  return false;
}
function musicFilter(list, q) {
  let out = [];
  for (let s of list) { if (isUnwanted(s)) continue; out.push(s); }
  out = [...new Set(out)];
  out.sort((a, b) => {
    let aScore = MUSIC_HINT.some(h => a.toLowerCase().includes(h)) ? 0 : 1;
    let bScore = MUSIC_HINT.some(h => b.toLowerCase().includes(h)) ? 0 : 1;
    return aScore - bScore;
  });
  return out.slice(0, 10);
}
app.get("/s3", (req, res) => res.json({ ok: true, port: 4002, app: "YT Music Suggest V3" }));
app.get("/s3/health", (req, res) => res.json({ ok: true, port: 4002, music_only: true }));
app.get("/suggest", async (req, res) => {
  let q = (req.query.q || "").trim();
  if (!q) return res.json({ ok: true, q: "", suggestions: [] });
  let cached = getSuggestCache("music:" + q.toLowerCase());
  if (cached) return res.json({ ok: true, q, cached: true, suggestions: cached, music_only: true });
  try {
    let url1 = `https://suggestqueries.google.com/complete/search?client=firefox&ds=ytm&q=${encodeURIComponent(q)}`;
    let r1 = await fetch(url1, { headers: { "User-Agent": "Mozilla/5.0 (Linux; Android 14) Chrome/120" } });
    let t1 = await r1.text();
    let d1 = JSON.parse(t1);
    let sug1 = (d1[1] || []).map(x => typeof x === "string" ? x : x[0]);
    let url2 = `https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&q=${encodeURIComponent(q)}`;
    let r2 = await fetch(url2, { headers: { "User-Agent": "Mozilla/5.0 (Linux; Android 14) Chrome/120" } });
    let t2 = await r2.text();
    let d2 = JSON.parse(t2);
    let sug2 = (d2[1] || []).map(x => typeof x === "string" ? x : x[0]);
    let combined = [...new Set([...sug1, ...sug2])];
    let filtered = musicFilter(combined, q);
    if (filtered.length < 3) {
      filtered.push(`${q} song`, `${q} lyrics`, `${q} official video`);
      filtered = [...new Set(filtered)];
    }
    console.log("[4002] Music:", q, "->", filtered.slice(0, 4));
    setSuggestCache("music:" + q.toLowerCase(), filtered);
    res.json({ ok: true, q, suggestions: filtered, music_only: true });
  } catch (e) {
    console.log("[4002] Error:", e.message);
    res.json({ ok: false, error: e.message, suggestions: [`${q} song`, `${q} lyrics`] });
  }
});

// ============================================================
// SERVER 4 - YT SEARCH FIXED (5001) -> /s4/* + /yt
// ============================================================
async function searchInnertube(query) {
  try {
    let res = await fetch("https://www.youtube.com/youtubei/v1/search?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8", {
      method: "POST",
      headers: { "Content-Type": "application/json", "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0 Safari/537.36" },
      body: JSON.stringify({ context: { client: { clientName: "WEB", clientVersion: "2.20240111.09.00" } }, query: query })
    });
    let j = await res.json();
    let contents = j?.contents?.twoColumnSearchResultsRenderer?.primaryContents?.sectionListRenderer?.contents?.[0]?.itemSectionRenderer?.contents || [];
    let ids = [];
    for (let c of contents) { if (c.videoRenderer && c.videoRenderer.videoId) ids.push(c.videoRenderer.videoId); }
    return [...new Set(ids)];
  } catch (e) { return []; }
}
async function searchHTML(query) {
  try {
    let html = await fetch("https://www.youtube.com/results?search_query=" + encodeURIComponent(query), { headers: { "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120.0 Safari/537.36", "Accept-Language": "en-US,en;q=0.9" } }).then(r => r.text());
    let ids = [...html.matchAll(/"videoId":"([a-zA-Z0-9_-]{11})"/g)].map(m => m[1]);
    return [...new Set(ids)];
  } catch (e) { return []; }
}
async function searchYT(query) {
  let queries = [query, query + " official audio", query + " song"];
  for (let q of queries) {
    console.log("Trying:", q);
    let ids = await searchInnertube(q);
    if (ids.length > 0) {
      console.log("Found via Innertube:", ids[0]);
      return { id: ids[0], link: "https://www.youtube.com/watch?v=" + ids[0], short: "https://youtu.be/" + ids[0], all_ids: ids.slice(0, 5), method: "innertube", tried_query: q };
    }
    ids = await searchHTML(q);
    if (ids.length > 0) {
      console.log("Found via HTML:", ids[0]);
      return { id: ids[0], link: "https://www.youtube.com/watch?v=" + ids[0], short: "https://youtu.be/" + ids[0], all_ids: ids.slice(0, 5), method: "html", tried_query: q };
    }
    await new Promise(r => setTimeout(r, 300));
  }
  return null;
}
app.get("/s4", (req, res) => res.json({ ok: true, app: "BlackStrings YT SEARCH FIXED", port: 5001 }));
app.get("/s4/health", (req, res) => res.json({ ok: true, port: 5001 }));
app.get("/yt", async (req, res) => {
  let q = req.query.q || "";
  if (!q) return res.json({ ok: false, error: "Give ?q=SONG" });
  console.log("\n=== Search:", q, "===");
  let yt = await searchYT(q);
  if (!yt) return res.json({ ok: false, error: "No YT result", query: q });
  res.json({ ok: true, query: q, yt });
});

// ============================================================
// SERVER 5 - DOWNLOAD (7000) -> /s5/* + /download + /list
// ============================================================
const DL_DIR = "/sdcard/Download/BlackStrings";
if (!fs.existsSync(DL_DIR)) fs.mkdirSync(DL_DIR, { recursive: true });
app.get("/s5", (req, res) => res.json({ ok: true, app: "Download Server", port: 7000 }));
app.get("/s5/health", (req, res) => res.json({ ok: true, port: 7000 }));
app.get("/download", async (req, res) => {
  let id = req.query.id || "";
  let title = (req.query.title || "song").replace(/[^a-zA-Z0-9 _-]/g, "").trim() || "song";
  if (!id) return res.json({ ok: false, error: "Give ?id=" });
  let vid = id;
  let m = id.match(/(?:v=|youtu\.be\/)([a-zA-Z0-9_-]{11})/);
  if (m) vid = m[1];
  let fileName = `${title} - ${vid}.mp3`;
  let filePath = path.join(DL_DIR, fileName);
  if (fs.existsSync(filePath)) {
    console.log(`[7000] Already exists: ${fileName}`);
    return res.download(filePath, fileName);
  }
  console.log(`[7000] Downloading: ${title} (${vid})...`);
  let url = `https://www.youtube.com/watch?v=${vid}`;
  let cmd = `yt-dlp -x --audio-format mp3 --audio-quality 192K -o "${filePath}" --no-playlist "${url}"`;
  exec(cmd, { timeout: 120000 }, (err, stdout, stderr) => {
    if (err) { console.log("[7000] Fail:", err.message); return res.json({ ok: false, error: "Download failed - Try again" }); }
    if (!fs.existsSync(filePath)) return res.json({ ok: false, error: "File not created" });
    console.log(`[7000] Done: ${fileName}`);
    res.download(filePath, fileName);
  });
});
app.get("/list", (req, res) => {
  let files = fs.existsSync(DL_DIR) ? fs.readdirSync(DL_DIR).filter(f => f.endsWith(".mp3")) : [];
  res.json({ ok: true, count: files.length, files });
});

// ===== UNIFIED LISTEN - ONLY ONE =====
app.listen(PORT, "0.0.0.0", () => {
  console.log(`BlackStrings ULTIMATE ON http://0.0.0.0:${PORT}`);
  console.log(`Main: /playlist /search /audio /play | S2: /s2/playlist | Suggest: /suggest | YT: /yt | Download: /download`);
});
