# NekoCore

Penulisan ulang konsep BlackBox64 (sandbox / klon aplikasi) dengan **Rust + Java + Kotlin**.
Ditulis dari analisis `BlackBox64.apk` (manifest, kelas, simbol native). Tidak ada kode asli yang disalin.

| Lapisan | Bahasa | Isi |
|---|---|---|
| `native/` | **Rust** | Pemetaan path (storage virtual vs asli), hook GOT/PLT untuk `open/stat/mkdir/...`, JNI |
| `app/src/main/java` | **Java** | Hook framework (ActivityManager, PackageManager, ActivityThread), installer, registry, fake location, loader Xposed |
| `app/src/main/kotlin` | **Kotlin** | UI bergaya launcher: grid app, tambah app, storage, fake location, microG, Xposed |

## Cara kerja singkat

1. **Tambah app**: APK disalin ke `files/apps/<pkg>/base.apk` (+ lib native arm64). Data guest ada di `files/virtual/0/<pkg>/{data,data_de,sdcard}`.
2. **Launch**: host menjalankan `ProxyActivity$P<n>` di proses terpisah `:p<n>` (5 slot). `BoxApplication` di proses itu memanggil `GuestRuntime.bootstrap`.
3. **Bootstrap** (satu kali per proses): init Rust + hook libc, hook `IActivityManager` / `IActivityTaskManager` / `IPackageManager` / `ILocation`, pasang callback ke `ActivityThread.mH`.
4. Saat `LaunchActivityItem` lewat, `ActivityInfo` + `Intent` stub **ditukar** dengan milik guest; ActivityThread lalu membangun `LoadedApk` + class loader dari APK guest.
5. Semua argumen String bernama paket guest diganti nama paket host sebelum sampai ke system_server (uid proses = uid host).

## Storage: terpisah tapi bisa menjangkau storage asli

Data privat dan `Android/data|obb|media` **selalu** virtual. Untuk `/sdcard` ada 3 mode per app (`pathmap.rs`):

* **Hybrid** (default): `DCIM, Download, Pictures, Movies, Music, Documents, ...` = storage asli; folder lain yang dibuat guest masuk sdcard virtual. Folder asli tambahan bisa di-allow-list (mis. `WhatsApp/Media`).
* **Isolated**: storage asli tidak terlihat.
* **Full access**: seluruh `/sdcard` asli.

Di Android 11+ semua mode selain Isolated butuh izin "All files access" untuk NekoCore (ada tombolnya di layar Storage).

## Build

```
rustup target add aarch64-linux-android
cargo install cargo-ndk
export ANDROID_NDK_HOME=/path/ke/ndk
./gradlew assembleDebug        # otomatis menjalankan cargo ndk (lihat app/build.gradle.kts)
```

Tes Rust (jalan di Linux biasa, tanpa Android): `cd native && cargo test`.

## Status yang jujur

**Sudah diverifikasi** (di Linux x86_64): logika `pathmap` (9 tes), hook GOT sungguhan pada biner uji, dan tes integrasi yang membuktikan `fs::write("/data/data/com.game/...")` dan `/sdcard/...` mendarat di folder virtual.

**Belum pernah dikompilasi/dijalankan di Android** (lingkungan pembuatan tidak punya SDK/NDK/device dan akses Maven diblokir). Java lolos pengecekan sintaks; Kotlin hanya ditinjau manual. Harapkan beberapa error kompilasi kecil dan beberapa iterasi di device nyata. Versi dependency Pine (`0.3.0` / `0.2.0`) dan nama API `PineXposed` ditulis dari ingatan, cek ulang di Maven Central.

**Belum ada / batas diketahui**
* Service, ContentProvider, BroadcastReceiver milik guest belum divirtualisasi (hanya Activity). App yang bergantung pada service sendiri akan terbatas.
* Notifikasi, PendingIntent, widget, izin runtime guest (izin dicek terhadap host, jadi host harus punya izinnya).
* Fake location: Android 12+ memakai `onLocationChanged(List, IRemoteCallback)` dan kami kirim callback `null`; belum diuji.
* GMS: salinan Play services biasanya tidak bisa menjadi GMS "sistem"; hasil parsial.
* Hidden-API bypass (meta-reflection) bisa gagal di Android versi sangat baru.
* Tidak ada fitur menyembunyikan Xposed/sandbox dari deteksi aplikasi (sengaja tidak dibuat).
* Hanya arm64-v8a. Hook GOT tidak menangani relokasi packed (`DT_ANDROID_REL`/RELR); library yang memakainya tidak ter-hook.

## Build APK dari HP (tanpa PC)

1. Buat repo baru di GitHub (browser/aplikasi GitHub), lalu unggah **seluruh isi** folder ini (termasuk `.github`).
2. Buka tab **Actions** → workflow **Build APK** (jalan otomatis tiap push, atau tekan *Run workflow*).
3. Setelah hijau, buka run-nya → **Artifacts** → unduh `NekoCore-debug-apk` → ekstrak → pasang APK-nya.
4. Kalau merah, buka log langkah yang gagal dan kirim ke saya untuk diperbaiki.

## microG (pengganti Google Play services)

Layar **microG** mengunduh microG dari repo resminya (`microg.org/fdroid/repo`, dicek hash SHA-256) atau memasang dari file APK, lalu memasukkannya ke sandbox. Di dalam sandbox, `getPackageInfo("com.google.android.gms")` mengembalikan microG dengan **tanda tangan Google** yang dibaca dari HP (kalau HP punya Google Play services). Kalau HP tidak punya, aplikasi yang memverifikasi tanda tangan Google akan menolak microG.

**Belum jalan:** service milik guest belum divirtualisasi, jadi aplikasi lain di sandbox belum bisa terhubung ke service microG. Ini pekerjaan berikutnya (ProxyService + routing bind/start).

## Perbaikan terbaru
* Hidden-API bypass memakai library LSPosed (lebih tahan di Android baru) dan dipanggil di semua proses.
* Context guest memakai nama paket host sebagai "op package"/AttributionSource, supaya system service tidak menolak (SecurityException "package does not belong to uid").
* `credentialProtectedDataDir` diisi.
