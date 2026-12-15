# File Manager & MCP Bawaan DevBox (v1.2.43)

Server file bawaan app untuk home rootfs aktif (`<rootfs>/home/coder`),
plus endpoint MCP JSON-RPC di server yang sama.

## Desain keamanan

- **Default mati.** Hanya nyala dari section "File Manager & MCP" di
  Dashboard. App start tidak pernah menyalakannya.
- **Bind 127.0.0.1:18080 saja.** Port layanan DevBox lain: code-server
  8080, preview dev server 3000/5173/8000. Server tidak membuka LAN dan
  tidak memakai sertifikat self-signed. HTTPS disediakan tunnel
  Cloudflare user: arahkan ingress tunnel ke `http://127.0.0.1:18080`,
  HTTPS diterminasi Cloudflare.
- **Token wajib.** Digenerate app (32 byte SecureRandom, base64url),
  ditampilkan di Dashboard, bisa diganti (token lama + semua sesi web
  langsung tidak berlaku). Semua endpoint `/api/` dan `/mcp` menolak
  tanpa token (401), perbandingan constant-time, token tidak dicetak ke
  log dan tidak pernah lewat URL query.
- **Web UI:** login token -> cookie sesi `HttpOnly; SameSite=Strict`
  (ditambah `Secure` bila tunnel meneruskan `X-Forwarded-Proto: https`).
  Mutasi lewat cookie wajib header `X-DevBox-Request: 1` (anti-CSRF).
  Login gagal dibatasi (20 gagal/5 menit -> kunci 60 detik).
- **Cakupan:** hanya `home/coder` di rootfs aktif (root:
  `/data/local/devbox-chroot/home/coder`, noroot:
  `filesDir/rootfs/home/coder`). Bila home belum ada, server menolak
  nyala dengan pesan jelas, tidak dialihkan ke `/sdcard`. Path klien
  selalu relatif; path absolut, segmen `..`, dan symlink yang keluar
  cakupan (di tengah path maupun target akhir, termasuk target
  rename/upload) ditolak lewat canonical-path guard.
- **Backend file:** flavor noroot memakai java.io langsung. Flavor root
  memakai proses `su` per operasi (rootfs `/data/local` tidak terjangkau
  uid app); path dikutip single-quote, hasil tulis di-chown `1000:1000`
  agar tetap milik user coder.
- **Batas:** upload maks 100 MB per file, baca/tulis teks MCP maks
  256 KB, header HTTP maks 32 KB, daftar folder maks 5000 entri,
  timeout socket 60 detik, pool 8 thread. Request malformed hanya
  menutup koneksinya sendiri.

## Endpoint web/API

| Method | Path | Keterangan |
| --- | --- | --- |
| GET | `/` | Web UI (login, list, breadcrumb, download, upload, mkdir, rename, hapus) |
| POST | `/api/login` | Body `{"token":"..."}` -> cookie sesi |
| POST | `/api/logout` | Hapus sesi |
| GET | `/api/info` | Cakupan + batas ukuran |
| GET | `/api/list?path=<rel>` | Isi folder (nama/ukuran/mtime/tipe) |
| GET | `/api/download?path=<rel>` | Unduh file (stream) |
| POST | `/api/upload?path=<rel>[&overwrite=1]` | Multipart, part `file` |
| POST | `/api/mkdir` | `{"path":"<rel>","name":"..."}` |
| POST | `/api/rename` | `{"path":"<rel>","newName":"..."}` |
| POST | `/api/delete` | `{"path":"<rel>"}` (home tidak bisa dihapus) |

API selain login menerima `Authorization: Bearer <token>` atau cookie
sesi web.

## MCP

`POST /mcp`, JSON-RPC 2.0, header `Authorization: Bearer <token>`
(cookie sesi web juga diterima). Method: `initialize`, `ping`,
`tools/list`, `tools/call`, notifikasi dijawab 202.

Tool: `file_info`, `file_list`, `file_stat`, `file_read`,
`file_write`, `file_mkdir`, `file_rename`, `file_delete`.
`file_read`/`file_write` hanya teks UTF-8 maks 256 KB; file biner atau
lebih besar ditolak dengan arahan unduh lewat web UI.

Contoh:

```bash
curl -X POST https://<hostname-tunnel>/mcp \
  -H "Authorization: Bearer <token>" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"contoh","version":"1"}}}'

curl -X POST https://<hostname-tunnel>/mcp \
  -H "Authorization: Bearer <token>" \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"file_list","arguments":{"path":"projects"}}}'
```

Konfigurasi klien MCP (streamable HTTP) cukup URL
`https://<hostname-tunnel>/mcp` + header Authorization di atas.

## Belum terbukti tanpa tes HP

- Backend root-shell di perangkat nyata (perilaku `su`, `stat -c`,
  `readlink -f`, `base64` toybox) belum diuji di HP.
- Akses lewat tunnel Cloudflare nyata dan klien MCP pihak ketiga belum
  diuji; yang terbukti adalah smoke test HTTP lokal di host terhadap
  kode server yang sama (backend direct).
