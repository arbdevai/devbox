package com.arbdev.devbox.fileserver

/**
 * Halaman web file manager, disajikan server itu sendiri.
 * True-neutral OLED (R=G=B), tanpa emoji dekoratif. Nama file selalu
 * dimasukkan lewat textContent agar nama file tidak bisa menyuntikkan
 * HTML/JS (XSS dari nama file).
 */
object FileManagerWebUi {

    val page: String = """
<!DOCTYPE html>
<html lang="id">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>DevBox File Manager</title>
<style>
  * { box-sizing: border-box; }
  body { margin: 0; background: #000000; color: #f2f2f2;
         font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; }
  header { background: #121212; border-bottom: 1px solid #2a2a2a;
           padding: 14px 16px; display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
  header h1 { font-size: 17px; margin: 0; font-weight: 650; }
  header .scope { color: #a8a8a8; font-size: 12px; font-family: ui-monospace, monospace; }
  header .spacer { flex: 1; }
  main { max-width: 960px; margin: 0 auto; padding: 16px; }
  .card { background: #121212; border: 1px solid #2a2a2a; border-radius: 12px; padding: 16px; }
  .hidden { display: none !important; }
  label { display: block; font-size: 13px; color: #c8c8c8; margin-bottom: 6px; }
  input[type="password"], input[type="text"] {
    width: 100%; background: #1c1c1c; color: #f2f2f2; border: 1px solid #3a3a3a;
    border-radius: 8px; padding: 10px 12px; font-size: 14px; }
  input[type="password"]:focus, input[type="text"]:focus { outline: 2px solid #f2f2f2; outline-offset: 0; }
  button { background: #f2f2f2; color: #000000; border: 1px solid #f2f2f2;
           border-radius: 8px; padding: 9px 14px; font-size: 13px; font-weight: 600; cursor: pointer; }
  button.secondary { background: #1c1c1c; color: #f2f2f2; border-color: #3a3a3a; }
  button.danger { background: #1c1c1c; color: #ff8a80; border-color: #5a2a2a; }
  button.small { padding: 5px 10px; font-size: 12px; }
  button:disabled { opacity: 0.45; cursor: default; }
  .error { color: #ff8a80; font-size: 13px; margin-top: 10px; white-space: pre-wrap; }
  .note { color: #a8a8a8; font-size: 12px; line-height: 1.55; }
  .toolbar { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; margin-bottom: 12px; }
  .breadcrumb { display: flex; gap: 4px; flex-wrap: wrap; align-items: center;
                font-family: ui-monospace, monospace; font-size: 13px; margin-bottom: 12px; }
  .breadcrumb button { background: none; border: none; color: #f2f2f2; padding: 4px 6px;
                       font-family: inherit; font-size: 13px; font-weight: 600; }
  .breadcrumb button:hover { text-decoration: underline; }
  .breadcrumb .sep { color: #6e6e6e; }
  table { width: 100%; border-collapse: collapse; font-size: 13px; }
  th { text-align: left; color: #a8a8a8; font-weight: 600; padding: 8px;
       border-bottom: 1px solid #2a2a2a; }
  td { padding: 8px; border-bottom: 1px solid #1e1e1e; vertical-align: middle; }
  tr:hover td { background: #161616; }
  .name { font-family: ui-monospace, monospace; word-break: break-all; }
  .name button { background: none; border: none; color: #f2f2f2; padding: 0;
                 font-family: inherit; font-size: 13px; font-weight: 600; text-align: left; }
  .name button:hover { text-decoration: underline; }
  .meta { color: #a8a8a8; white-space: nowrap; }
  .tag { color: #a8a8a8; border: 1px solid #3a3a3a; border-radius: 6px;
         padding: 1px 6px; font-size: 11px; margin-left: 8px; white-space: nowrap; }
  .actions { white-space: nowrap; text-align: right; }
  .actions button { margin-left: 6px; }
  .empty { color: #a8a8a8; padding: 24px 8px; text-align: center; font-size: 13px; }
  .row-form { display: flex; gap: 8px; margin-bottom: 12px; }
  .row-form input { flex: 1; }
  @media (max-width: 640px) {
    .meta-size, .meta-time { display: none; }
    td, th { padding: 8px 4px; }
  }
</style>
</head>
<body>
<header>
  <h1>DevBox File Manager</h1>
  <span class="scope">home/coder</span>
  <span class="spacer"></span>
  <button id="logoutBtn" class="secondary small hidden" type="button">Keluar</button>
</header>
<main>
  <section id="loginCard" class="card hidden">
    <label for="tokenInput">Token file manager (dari layar DevBox di HP)</label>
    <input id="tokenInput" type="password" autocomplete="current-password" placeholder="Tempel token di sini">
    <div style="margin-top:12px">
      <button id="loginBtn" type="button">Masuk</button>
    </div>
    <div id="loginError" class="error"></div>
    <p class="note">Server ini hanya bind 127.0.0.1 di HP. Akses jarak jauh lewat tunnel
    Cloudflare Anda yang meneruskan HTTPS ke alamat lokal ini. Token tidak pernah
    dikirim lewat URL; sesi web memakai cookie HttpOnly.</p>
  </section>

  <section id="appCard" class="hidden">
    <nav id="breadcrumb" class="breadcrumb"></nav>
    <div class="toolbar">
      <button id="upBtn" class="secondary small" type="button">Naik</button>
      <button id="refreshBtn" class="secondary small" type="button">Muat ulang</button>
      <button id="mkdirBtn" class="secondary small" type="button">Folder baru</button>
      <button id="uploadBtn" class="small" type="button">Upload file</button>
      <input id="fileInput" type="file" class="hidden">
      <span id="limitNote" class="note"></span>
    </div>
    <div id="mkdirRow" class="row-form hidden">
      <input id="mkdirInput" type="text" placeholder="Nama folder baru">
      <button id="mkdirConfirm" type="button">Buat</button>
      <button id="mkdirCancel" class="secondary" type="button">Batal</button>
    </div>
    <div id="renameRow" class="row-form hidden">
      <input id="renameInput" type="text" placeholder="Nama baru">
      <button id="renameConfirm" type="button">Simpan</button>
      <button id="renameCancel" class="secondary" type="button">Batal</button>
    </div>
    <div id="appError" class="error"></div>
    <div class="card" style="padding:4px 8px">
      <table>
        <thead>
          <tr>
            <th>Nama</th>
            <th class="meta-size">Ukuran</th>
            <th class="meta-time">Diubah</th>
            <th style="text-align:right">Aksi</th>
          </tr>
        </thead>
        <tbody id="fileRows"></tbody>
      </table>
      <div id="emptyNote" class="empty hidden">Folder kosong.</div>
    </div>
    <p class="note" style="margin-top:12px">Cakupan hanya home/coder di rootfs DevBox.
    Symlink yang keluar cakupan ditolak. MCP tersedia di endpoint /mcp dengan header
    Authorization: Bearer &lt;token&gt;.</p>
  </section>
</main>
<script>
"use strict";
var currentPath = "";
var currentEntries = [];
var renameTarget = null;
var maxUploadBytes = 0;

function el(id) { return document.getElementById(id); }
function show(node, visible) { node.classList.toggle("hidden", !visible); }

function apiFetch(url, options) {
  options = options || {};
  options.headers = options.headers || {};
  options.headers["X-DevBox-Request"] = "1";
  return fetch(url, options).then(function (resp) {
    if (resp.status === 401) {
      showLogin();
      throw new Error("Sesi berakhir, login lagi.");
    }
    return resp;
  });
}

function readError(resp) {
  return resp.json().then(function (body) {
    return (body && body.error) ? body.error : ("HTTP " + resp.status);
  }).catch(function () { return "HTTP " + resp.status; });
}

function showLogin() {
  show(el("loginCard"), true);
  show(el("appCard"), false);
  show(el("logoutBtn"), false);
}

function showApp() {
  show(el("loginCard"), false);
  show(el("appCard"), true);
  show(el("logoutBtn"), true);
}

function formatSize(bytes) {
  if (bytes < 1024) return bytes + " B";
  var units = ["KB", "MB", "GB", "TB"];
  var value = bytes;
  var unit = "B";
  for (var i = 0; i < units.length; i++) {
    value = value / 1024;
    unit = units[i];
    if (value < 1024) break;
  }
  return value.toFixed(value >= 100 ? 0 : 1) + " " + unit;
}

function formatTime(ms) {
  if (!ms) return "-";
  var d = new Date(ms);
  function pad(n) { return (n < 10 ? "0" : "") + n; }
  return d.getFullYear() + "-" + pad(d.getMonth() + 1) + "-" + pad(d.getDate()) +
    " " + pad(d.getHours()) + ":" + pad(d.getMinutes());
}

function renderBreadcrumb() {
  var nav = el("breadcrumb");
  nav.textContent = "";
  var parts = currentPath === "" ? [] : currentPath.split("/");
  function addCrumb(label, path) {
    var btn = document.createElement("button");
    btn.type = "button";
    btn.textContent = label;
    btn.addEventListener("click", function () { loadList(path); });
    nav.appendChild(btn);
  }
  addCrumb("home/coder", "");
  var acc = "";
  parts.forEach(function (part) {
    var sep = document.createElement("span");
    sep.className = "sep";
    sep.textContent = "/";
    nav.appendChild(sep);
    acc = acc === "" ? part : acc + "/" + part;
    addCrumb(part, acc);
  });
  el("upBtn").disabled = currentPath === "";
}

function renderRows() {
  var tbody = el("fileRows");
  tbody.textContent = "";
  show(el("emptyNote"), currentEntries.length === 0);
  currentEntries.forEach(function (entry) {
    var tr = document.createElement("tr");

    var tdName = document.createElement("td");
    tdName.className = "name";
    if (entry.isDirectory) {
      var btn = document.createElement("button");
      btn.type = "button";
      btn.textContent = entry.name + "/";
      btn.addEventListener("click", function () { loadList(entry.path); });
      tdName.appendChild(btn);
    } else {
      var span = document.createElement("span");
      span.textContent = entry.name;
      tdName.appendChild(span);
    }
    if (entry.isSymlink) {
      var tag = document.createElement("span");
      tag.className = "tag";
      tag.textContent = "symlink";
      tdName.appendChild(tag);
    }
    tr.appendChild(tdName);

    var tdSize = document.createElement("td");
    tdSize.className = "meta meta-size";
    tdSize.textContent = entry.isDirectory ? "-" : formatSize(entry.size);
    tr.appendChild(tdSize);

    var tdTime = document.createElement("td");
    tdTime.className = "meta meta-time";
    tdTime.textContent = formatTime(entry.modifiedMs);
    tr.appendChild(tdTime);

    var tdActions = document.createElement("td");
    tdActions.className = "actions";
    if (!entry.isDirectory) {
      var dl = document.createElement("button");
      dl.type = "button";
      dl.className = "secondary small";
      dl.textContent = "Unduh";
      dl.addEventListener("click", function () { downloadFile(entry); });
      tdActions.appendChild(dl);
    }
    var rn = document.createElement("button");
    rn.type = "button";
    rn.className = "secondary small";
    rn.textContent = "Rename";
    rn.addEventListener("click", function () { startRename(entry); });
    tdActions.appendChild(rn);

    var del = document.createElement("button");
    del.type = "button";
    del.className = "danger small";
    del.textContent = "Hapus";
    del.addEventListener("click", function () { deleteEntry(entry); });
    tdActions.appendChild(del);

    tr.appendChild(tdActions);
    tbody.appendChild(tr);
  });
}

function setError(message) { el("appError").textContent = message || ""; }

function loadList(path) {
  setError("");
  return apiFetch("/api/list?path=" + encodeURIComponent(path))
    .then(function (resp) {
      if (!resp.ok) return readError(resp).then(function (msg) { throw new Error(msg); });
      return resp.json();
    })
    .then(function (body) {
      currentPath = body.path;
      currentEntries = body.entries;
      renderBreadcrumb();
      renderRows();
      if (body.truncated) setError("Daftar terpotong: folder berisi lebih dari batas tampilan.");
    })
    .catch(function (err) { setError(err.message); });
}

function downloadFile(entry) {
  var a = document.createElement("a");
  a.href = "/api/download?path=" + encodeURIComponent(entry.path);
  a.download = entry.name;
  document.body.appendChild(a);
  a.click();
  a.remove();
}

function deleteEntry(entry) {
  var kind = entry.isDirectory ? "folder beserta isinya" : "file";
  if (!window.confirm("Hapus " + kind + " \"" + entry.name + "\"? Tindakan ini tidak bisa dibatalkan.")) return;
  apiFetch("/api/delete", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ path: entry.path })
  }).then(function (resp) {
    if (!resp.ok) return readError(resp).then(function (msg) { throw new Error(msg); });
    return loadList(currentPath);
  }).catch(function (err) { setError(err.message); });
}

function startRename(entry) {
  renameTarget = entry;
  el("renameInput").value = entry.name;
  show(el("renameRow"), true);
  el("renameInput").focus();
  el("renameInput").select();
}

function confirmRename() {
  if (!renameTarget) return;
  var newName = el("renameInput").value.trim();
  if (!newName) { setError("Nama baru kosong."); return; }
  apiFetch("/api/rename", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ path: renameTarget.path, newName: newName })
  }).then(function (resp) {
    if (!resp.ok) return readError(resp).then(function (msg) { throw new Error(msg); });
    renameTarget = null;
    show(el("renameRow"), false);
    return loadList(currentPath);
  }).catch(function (err) { setError(err.message); });
}

function uploadFile(file, overwrite) {
  if (maxUploadBytes > 0 && file.size > maxUploadBytes) {
    setError("File " + formatSize(file.size) + " melebihi batas upload " + formatSize(maxUploadBytes) + ".");
    return;
  }
  var form = new FormData();
  form.append("file", file, file.name);
  var url = "/api/upload?path=" + encodeURIComponent(currentPath) + (overwrite ? "&overwrite=1" : "");
  el("uploadBtn").disabled = true;
  el("uploadBtn").textContent = "Mengupload...";
  apiFetch(url, { method: "POST", body: form })
    .then(function (resp) {
      if (resp.status === 409 && !overwrite) {
        if (window.confirm("File \"" + file.name + "\" sudah ada. Timpa?")) {
          return uploadFile(file, true);
        }
        return null;
      }
      if (!resp.ok) return readError(resp).then(function (msg) { throw new Error(msg); });
      return loadList(currentPath);
    })
    .catch(function (err) { setError(err.message); })
    .then(function () {
      el("uploadBtn").disabled = false;
      el("uploadBtn").textContent = "Upload file";
      el("fileInput").value = "";
    });
}

el("loginBtn").addEventListener("click", function () {
  var token = el("tokenInput").value.trim();
  el("loginError").textContent = "";
  fetch("/api/login", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ token: token })
  }).then(function (resp) {
    if (!resp.ok) return readError(resp).then(function (msg) { throw new Error(msg); });
    el("tokenInput").value = "";
    return initApp();
  }).catch(function (err) { el("loginError").textContent = err.message; });
});
el("tokenInput").addEventListener("keydown", function (event) {
  if (event.key === "Enter") el("loginBtn").click();
});
el("logoutBtn").addEventListener("click", function () {
  fetch("/api/logout", { method: "POST" }).then(showLogin).catch(showLogin);
});
el("upBtn").addEventListener("click", function () {
  var idx = currentPath.lastIndexOf("/");
  loadList(idx < 0 ? "" : currentPath.substring(0, idx));
});
el("refreshBtn").addEventListener("click", function () { loadList(currentPath); });
el("mkdirBtn").addEventListener("click", function () {
  show(el("mkdirRow"), true);
  el("mkdirInput").focus();
});
el("mkdirCancel").addEventListener("click", function () { show(el("mkdirRow"), false); });
el("mkdirConfirm").addEventListener("click", function () {
  var name = el("mkdirInput").value.trim();
  if (!name) { setError("Nama folder kosong."); return; }
  apiFetch("/api/mkdir", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ path: currentPath, name: name })
  }).then(function (resp) {
    if (!resp.ok) return readError(resp).then(function (msg) { throw new Error(msg); });
    el("mkdirInput").value = "";
    show(el("mkdirRow"), false);
    return loadList(currentPath);
  }).catch(function (err) { setError(err.message); });
});
el("renameCancel").addEventListener("click", function () {
  renameTarget = null;
  show(el("renameRow"), false);
});
el("renameConfirm").addEventListener("click", confirmRename);
el("uploadBtn").addEventListener("click", function () { el("fileInput").click(); });
el("fileInput").addEventListener("change", function () {
  if (el("fileInput").files.length > 0) uploadFile(el("fileInput").files[0], false);
});

function initApp() {
  return apiFetch("/api/info")
    .then(function (resp) {
      if (!resp.ok) return readError(resp).then(function (msg) { throw new Error(msg); });
      return resp.json();
    })
    .then(function (info) {
      maxUploadBytes = info.maxUploadBytes || 0;
      el("limitNote").textContent = "Batas upload " + formatSize(maxUploadBytes) + " per file";
      showApp();
      return loadList("");
    })
    .catch(function (err) {
      showLogin();
      el("loginError").textContent = err.message;
    });
}

initApp();
</script>
</body>
</html>
""".trimIndent()
}
