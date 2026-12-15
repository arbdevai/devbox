# STATE - DevBox Workstation

## Status Sesi Saat Ini
- **Fase**: Rilis v1.2.42 - Engine terminal jadi modul standalone `:terminal-engine`
- **Versi Terpasang/Rilis**: v1.2.42 (versionCode 10242)
- **Device Mode**: Root Native (Chroot ARM64)
- **CI Runner**: GitHub Actions (run rilis v1.2.41 dipantau setelah push; run sukses terakhir tercatat v1.2.38 Run ID `42400202679`)
- **Release URL**: https://github.com/arbdevai/devbox/releases/tag/v1.2.42

## Rekapitulasi Solusi & Eksekusi
1. [x] **OSC 52 Clipboard Synchronization**: Mengaktifkan `vterm_state_set_selection_callbacks` di `devbox_vterm_jni.c`, `NativeVTerm.kt`, dan `TerminalGridBuffer.kt`. Menyinkronkan clipboard langsung ke `ClipboardManager` Android via `DevBoxApplication.instance`.
2. [x] **Universal Clipboard Wrappers di Chroot**: Memasang wrapper otomatis untuk `xclip`, `xsel`, `wl-copy`, `wl-paste`, `termux-clipboard-set`, dan `termux-clipboard-get` yang terhubung ke `devbox-bridge copy` di `/usr/local/bin/`.
3. [x] **Dynamic Cursor Shape (DECSCUSR)**: Mengaktifkan `VTERM_PROP_CURSORSHAPE` di C JNI dan merender kursor dinamis (1: Block, 2: Underline, 3: Bar / I-Beam) di `TerminalCanvas` untuk Neovim, Vi, dan Micro.
4. [x] **Terminal Bell (ASCII BEL 0x07)**: Menghubungkan trigger BEL di `TerminalGridBuffer.kt` ke getaran haptik Android (`Vibrator` / `HapticFeedback`).
5. [x] **Ukuran Buffer OSC 52**: Menaikkan `MAX_OSC_LEN` dari 4KB ke 256KB agar tidak terpotong saat menyalin kode berukuran besar.
6. [x] **Pemulihan imePadding**: Menjaga dock Extra Keys (CTRL, ALT, MIC) tetap melayang di atas keyboard virtual.
7. [x] **Force 80 Columns**: Anti-fallback chart visual AGY.
8. [x] **v1.2.39**: Fix mouse tracking stuck after Ctrl+C in AI CLI.
9. [x] **v1.2.40**: Fix alt-screen transition state and DEC 2026 flush watchdog.
10. [x] **Banner MOTD 46 Kolom (v1.2.41)**: Semua baris panel `devbox_banner` di `ChrootManager.kt` diseragamkan tepat 46 kolom (sebelumnya border 46, header 43, data 47, nav 41); template `.bashrc` naik v5 ke v6 termasuk kondisi rewrite agar `.bashrc` lama di HP ikut terganti.
11. **Modul `:terminal-engine` (v1.2.42)**: Engine terminal dipisah dari `:app` jadi modul Gradle library standalone. Isi modul: `NativeVTerm`, `TerminalGridBuffer` (termasuk Kitty Graphics, safety net mouse, alt-screen + watchdog DEC 2026), `TerminalSessionManager`/`NativeTerminalSession`, `TerminalInputView`, `TerminalTheme`, interface baru `TerminalBackend`/`PtySession` (`TerminalBackend.kt`), dan native libvterm+JNI (`src/main/cpp/`, CMake di modul, `libdevbox-term.so` ikut AAR modul). Package Kotlin tetap `com.arbdev.devbox.terminal` agar simbol JNI tidak berubah; namespace library `com.arbdev.devbox.terminal.engine`. Decoupling: engine tidak lagi import `ChrootManager`/`FlavorConfig`/`DevBoxApplication`/`AppLogger` — rootfs Kitty di-inject via `TerminalGridBuffer.rootfsPathProvider`, URL/notifikasi/clipboard/bell/log/debug-log lewat callback `TerminalBackend`, start/resize/terminate/cleanup PTY lewat `TerminalBackend` (interrupt ada di interface tapi TIDAK dipanggil jalur Ctrl+C; Ctrl+C tetap byte 0x03 saja). Sisi app: `DevBoxTerminalBackend` (backend/) membungkus jalur lama ChrootManager -> LinuxEnvironment (root ChrootBackend / noroot PRootBackend), dipasang via `TerminalSessionManager.installBackend()` di `DevBoxApplication.onCreate`. `:app` bergantung `implementation(project(":terminal-engine"))`; `externalNativeBuild` pindah dari app ke modul. Perilaku terminal tidak berubah (file native + NativeVTerm/InputView/Theme byte-identik, GridBuffer hanya rootfs-provider).
