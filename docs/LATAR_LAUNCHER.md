# Latar kamera 360 untuk AirCarLauncher

Panduan untuk membuat sisi launcher. 360 Viewer menggambar jalan dan sekeliling mobil, **tanpa mobil**, dari sudut kamera foto yang
dipakai launcher. Launcher menempatkan gambar itu di belakang foto mobilnya. Kamera dan kalibrasi tetap dipegang 360 Viewer.

Yang sudah ada di sini: `BackdropService` (pesan), `Backdrop` (menggambar), `PhotoView` (sudut dan tepi). Tersedia mulai versi 0.11.0.

## Menyambung

| | |
|---|---|
| Aksi | `com.viewer360.app.BACKDROP` |
| Paket | `com.viewer360.app.system`, kalau tidak ada `com.viewer360.app` |
| Syarat | *Setelan → Latar untuk AirCarLauncher* menyala di 360 Viewer, dan pemanggilnya paket `com.ekatama.carlauncher` |

Di manifest launcher, tambahkan ke `<queries>`:

```xml
<intent>
    <action android:name="com.viewer360.app.BACKDROP" />
</intent>
```

```kotlin
val intent = Intent("com.viewer360.app.BACKDROP").setPackage(paket)
// Android 10+: tanpa ini versi standalone bisa tidak mendapat kamera
val flags = Context.BIND_AUTO_CREATE or (if (Build.VERSION.SDK_INT >= 29) Context.BIND_INCLUDE_CAPABILITIES else 0)
context.bindService(intent, connection, flags)      // onServiceConnected: Messenger(binder)
```

## Pesan

Semua lewat `Messenger`. Ke 360 Viewer:

| `what` | Arti | Isi |
|---|---|---|
| 1 | Mulai, atau ganti ukuran/sudut | `replyTo` = Messenger launcher, `data` seperti di bawah |
| 2 | Berhenti | – |
| 4 | Pantau gigi mundur (versi pesan 2) | `arg1` 1 = mulai, 0 = berhenti; `arg2` 1 = launcher sendiri yang menampilkan arah mundur; `replyTo` |

| Kunci di `data` | Jenis | |
|---|---|---|
| `surface` | `Surface` | tempat menggambar |
| `width`, `height` | int | ukurannya, 16–4096 |
| `camera` | float[16] | matriks dari meter di jalan ke koordinat clip, lihat di bawah |
| `middle` | float | garis tengah mobil dalam meter, `(outside + inside + tread) / 2` dari `Stance` (Ayla: 0,745) |
| `wheelbase` | float | `Stance.wheelbase`; penting untuk mobil yang digambar lebih kecil seperti Air ev |
| `fade` | float[4] | boleh kosong. Meter dari bodi: mulai memudar dan hilang di belakang mobil, lalu di sisi penonton. Bawaan 3, 8, 1, 2.4 |
| `fps` | int | 1–30, bawaan 15 |

Balasannya `what` = 3, `arg2` = versi pesan (2 sejak 0.12.0), `arg1`:

| `arg1` | Arti | Yang sebaiknya dilakukan launcher |
|---|---|---|
| 1 | Gambar sudah masuk | tampilkan (muncul perlahan) |
| 2 | Kamera sedang dibuka | latar biasa |
| 3 | 360 Viewer sendiri sedang memakai kamera | latar biasa; gambarnya kembali sendiri |
| 4 | Kamera tidak bisa dipakai, atau aplikasi lain memakainya | latar biasa; coba lagi saat `onResume` |
| 5 | Belum diizinkan di Setelan 360 Viewer | beri tahu pengguna |
| 6 | Isi pesan salah | – |

Kirim 1 di `onResume`, setiap ukuran berubah, dan setiap mobil diganti. Kirim 2 di `onPause`, **sebelum** surface dilepas.

## Tampilan parkir

Sejak versi pesan 2, 360 Viewer juga bisa menggambar **mobilnya** (model 3D Ayla 1.2 R 2017) di tengah gambar kamera, dari dua sudut
sekaligus: satu untuk maju, satu untuk mundur. Saat gigi mundur masuk, sudutnya langsung berganti di sini, tanpa menunggu launcher.
Kirim pesan 1 dengan tambahan:

| Kunci di `data` | Jenis | |
|---|---|---|
| `camera`, `fade` | | sudut untuk maju; `middle` 0 dan tanpa `wheelbase`. Kedalamannya (baris ke-3) dipakai, jadi jarak dekat dan jauhnya harus pas |
| `reverse` | Bundle | `camera` dan `fade` untuk mundur. Kunci ini yang menyalakan tampilan parkir |
| `paint` | float[3] | warna cat |
| `plate` | String | nomor pelat, papan putih |
| `inset` | int[4] | boleh kosong. Kiri, atas, lebar, tinggi kotak untuk gambar kamera belakang dengan garis yang lurus; terisi hanya saat mundur |

Saat mundur ada garis lintasan dan jaraknya, mengikuti setelan *Garis jalur*. Sensor parkir, sein, pintu, dan lampu mundur ikut tampil.
Di luar jangkauannya gambar ini transparan; latar studionya digambar launcher.

### Siapa yang menampilkan arah mundur

Setelah pesan 4, 360 Viewer membalas `what` = 5 sekarang dan pada setiap perubahan: `arg1` bit 1 = gigi mundur, bit 2 = mode Demo;
`arg2` = versi pesan. Tidak ada balasan berarti versinya lebih lama. Kalau belum diizinkan, balasannya `what` = 3, `arg1` = 5.

Selama `arg2` pesan 4 bernilai 1, 360 Viewer **tidak** membuka layarnya sendiri saat mundur. Layarnya tetap terbuka kalau gambar di
launcher belum tampil 1,2 detik sesudah gigi mundur masuk, kameranya gagal, atau launcher menarik pesannya di tengah mundur. Jadi
launcher hanya boleh mengirim 1 selama tampilannya benar-benar terlihat: di depan, tanpa dialog di atasnya, dan gambarnya terus datang.

Sinyalnya berasal dari *Pantau sinyal kendaraan di latar belakang*; kalau itu mati, launcher tidak pernah tahu gigi mundur masuk.
*Setelan → Diagnostik → mundur* menirukannya.

## Matriks kamera

Sama dengan `world.vert`, jadi ikut berubah kalau angka di sana diubah. Sumbunya: meter dari as roda depan ke arah buntut, meter ke
kanan mobil, meter ke atas.

```kotlin
fun camera(vp: Viewport): FloatArray {
    val x = floatArrayOf(0.650f, -0.760f, 0f, 0.627f)
    val z = floatArrayOf(0.760f, 0.650f, 0f, 4.140f)
    val down = floatArrayOf(0f, 0f, -1f, 1.006f)
    val sx = 2f / vp.dw
    val sy = -2f / vp.dh
    val ox = -1f + 2f * vp.offX / vp.dw
    val oy = 1f - 2f * vp.offY / vp.dh
    return FloatArray(16) { i ->
        val c = i / 4
        when (i % 4) {
            0 -> (1004f * z[c] + 1473f * x[c]) * sx + ox * z[c]
            1 -> (297f * z[c] + 1473f * down[c]) * sy + oy * z[c]
            2 -> z[c] - if (c == 3) 1f else 0f
            else -> z[c]
        }
    }
}
```

## Menggambar

1. Di thread GL: buat tekstur `GL_TEXTURE_EXTERNAL_OES`, `SurfaceTexture(tekstur)`, `setDefaultBufferSize(width, height)`, lalu
   `Surface(surfaceTexture)`. Ukuran gambar latar sudah cukup, paling besar sekitar 1280×720.
2. `setOnFrameAvailableListener` → `requestRender()`; di `onDrawFrame` panggil `updateTexImage()` dan `getTransformMatrix()`.
   Launcher berhenti menggambar saat mobil diam, jadi frame baru harus membangunkannya.
3. Warnanya sudah dikalikan dengan transparansinya: `glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)`.
4. Urutan: langit → latar di luar tepi → **gambar 360 sepenuh layar** → foto mobil dan pelek → panel kaca. Gambar itu juga perlu masuk ke
   `blurScene()`, supaya kacanya memburamkan gambar yang sama, dan ke jalur mode ringan (`drawLite`).
5. Bayangan di bawah mobil sudah ada di gambar. Jangan gambar jalan, garis jalan, pagar, gedung, dan bayangan milik launcher di mode ini.
   Di luar tepi cukup langit di atas cakrawala dan warna jalan polos di bawahnya, sedikit lebih gelap ke arah penonton.
6. Kalau tidak ada frame baru lebih dari 1 detik, kembali ke latar biasa: gambar lama bukan keadaan sekarang.

Opsi di launcher: **Pengaturan › Pemandangan › Kamera 360**, hanya tampil kalau layanannya ditemukan. Bawaannya mati.

## Batasnya

- Gambar diproyeksikan ke jalan datar yang melengkung naik mulai 3,2 m dari bodi. Mobil atau orang yang sangat dekat tampak lebih
  besar dan melebar.
- Mode **Demo** di 360 Viewer juga berlaku di sini, jadi bisa dicoba tanpa kamera.
