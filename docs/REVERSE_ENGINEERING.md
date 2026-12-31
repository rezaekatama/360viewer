# Catatan bongkaran aplikasi asli

Hasil membaca `com.ivicar.avm` 1.0.0 (20220119-0124) supaya aplikasi ini bisa bekerja dengan mobil dan berkas
yang sama. Isinya hanya antarmuka: siaran, layanan, dan format berkas.

## Aplikasi dan perangkat

- minSdk 26, targetSdk 31, `sharedUserId=android.uid.system`, ditandatangani kunci uji platform AOSP
  (SHA-256 `C8:A2:E9:BC:…:51:19:2A:B8`).
- Platform AC8257 (Autochips/MediaTek), firmware HZBHD. Layar 1024×600 atau 1280×720.
- Mesin gambarnya pustaka native arm64 (`libicar3dalgo.so`), Java hanya antarmukanya.
- Kamera: Camera2 ID `12`, satu gambar 2560×1440 berisi 2×2 gambar 1280×720. Nomor kamera: depan 0, belakang 1,
  kiri 2, kanan 3. Letaknya di gambar gabungan adalah dugaan (kiri atas, kanan atas, kiri bawah, kanan bawah).

## Sinyal kendaraan

### Siaran (broadcast)

`com.percherry.roundadas.LOOK_AROUND_360_CAN` dan `…LOOK_AROUND_360_CAN_DataEvent`, dengan extra berupa teks JSON:

| Extra | Isi |
|---|---|
| `gear_box` | `mode`: P R D N S M |
| `light` | `turn_left`, `turn_right`: on/off/unknown |
| `double_flash` | `double_flash` |
| `speed` | `current_speed`, `accelerate_speed` |
| `radar` | `front[6]`, `back[6]` dalam meter, −1 = tidak ada |
| `steering_wheel` | `angle` ±350, `speed` |
| `door` | `front_left`, `front_right`, `back_left`, `back_right`, `hood`, `luggage` |

`com.percherry.roundadas.LOOK_AROUND_360_CAN_SPEECH` dengan extra int `car360cmd`:
50 buka, 51–55 depan/belakang/kiri/kanan/lebar, 58 2D, 59 3D, 62 putar, 63–65 radar, 66 tutup, 67 layar terbagi,
68 layar penuh, 69 foto.

### Layanan data HZBHD

`ServiceManager.getService("share_CANBUS")`, antarmuka `com.hzbhd.proxy.share.aidl.IShareDataService`:
`canbus.RadarFront`, `canbus.RadarRear` (tingkat × 0,15 m), `canbus.DoorInfo`, `canbus.Angle` (−25…25, arah
berlawanan dengan siaran), `canbus.SpeedInfo`.

### GPIO

`libBodaGpio.so`, kelas `com.hzbhd.midware.jni.BodaGpio`. `getReverse() == 0` berarti mundur; hanya dipakai bila
`/bhd/appconfig/CameraService/CameraAc8257.json` berisi `backcamera_type: 1`. Masukan 3 dan 4 adalah sein kiri dan
kanan, aktif rendah.

Pustaka ini bagian dari firmware, tidak ada di APK. Aplikasi asli membacanya sendiri lalu menyiarkan hasilnya, jadi siaran
itu hilang kalau aplikasi asli dinonaktifkan. Android 7+ menolak pustaka firmware untuk aplikasi di `/data/app`, kecuali
terdaftar di `public.libraries.txt`. Kalau ditolak, aplikasi ini memuatnya lewat *class loader* aplikasi asli (UID sama,
bawaan firmware), dan hanya selagi aplikasi asli nonaktif; lihat `InputLines.kt`.

Menonaktifkan hanya `MainActivity`-nya tidak bisa: `BhdEvent` tidak menangkap exception, sehingga layanannya jatuh setiap
kali mencoba membuka layar.

## Berkas config

Semua di `/bhd1/3603D/`. Fungsi cadangan USB menyalin berkas yang sama apa adanya.

### `360CarCalibconfig`

Struct C, little-endian, 32 bit per kata. Aplikasi membaca 0x408 byte pertama dan menulis 0x540 byte; sisanya
memori lain yang ikut tersalin. Bila lebih dari 10 nilai tidak masuk akal, semuanya diganti nilai bawaan.

| Kata | Tipe | Arti |
|---|---|---|
| 0, 1 | int | jenis lensa (0–0x35), jenis sensor (0–0x1c) |
| 2–4 | float | lebar, panjang, tinggi mobil (m) |
| 5 | float | jarak samping |
| 6 | int | jenis pola kain, lihat bawah |
| 7–9 | float | jarak sumbu roda, lebar jejak depan, as belakang ke ujung belakang |
| 10–12 | float | jarak pola depan ke ujung depan, pola belakang ke ujung belakang, spion ke pola depan |
| 13–16 | float | tinggi kamera 0–3 |
| 17–20 | float | geseran kamera 0–3 |
| 21–28 | int | pusat lensa (x, y) kamera 0–3, dalam piksel 1280×720; x harus 100–853 |
| 29–92 | int | 4 kamera × 8 titik × (x, y), dalam piksel |
| 93–96 | float | panjang area buta |
| byte 0x184, 0x185 | bool, char[128] | satu berkas tabel lensa untuk semua kamera |
| byte 0x205, 0x206 | bool, 4 × char[128] | berkas tabel lensa per kamera |

Posisi kamera tidak disimpan. Aplikasi menghitungnya setiap kali dari kedelapan titik.

**Urutan titik**: kain kiri di gambar lalu kain kanan; tiap kain jauh-kiri, jauh-kanan, dekat-kiri, dekat-kanan.

**Letak kain di jalan** menurut jenis pola. *Dalam* = jarak sisi dalam kain dari garis tengah mobil, *celah* =
jarak kain dari ujung mobil. Nilai di kata 10 dan 11 ternyata tidak dipakai versi ini.

| Pola | Dalam | Ukuran | Celah |
|---|---|---|---|
| 3, 7, 10, 35 | 1,3 | 0,6 | 0,3 |
| 6, 14, 37 | 1,3 | 1,0 | 0,1 |
| 20, 30, 38 | 1,3 | 1,0 | 0,25 |
| 23 | 1,2 | 1,2 | tetap: 2,68 m di depan dan 2,72 m di belakang titik tengah |
| 1, 2, 4, 5, 8, 9, 11, 12, 13, 36 | 1,1 | 1,0 | 0,1 |
| 15 | – | – | hanya 4 titik per kamera; tidak didukung |

Sumbu x aplikasi asli menunjuk ke kiri.

### `N.brp`: tabel lensa

Deretan float 32 bit:

```
langkah1, n1, tabel1[n1], langkah2, a, b, aspek, n2, tabel2[n2]
```

- `tabel1[r / langkah1]`: pengali dari jarak di gambar kamera ke jarak di gambar tanpa distorsi.
- `tabel2[r / langkah2]`: sebaliknya.
- `aspek` membagi/mengalikan y. `a` dan `b` tidak dipakai di jalur ini.

Rumus pembuatnya sama dengan model fisheye OpenCV: `r = f·θ(1 + k1θ² + k2θ⁴ + k3θ⁶ + k4θ⁸)`.

Urutan pencarian tabel lensa:

1. Bila jenis pola 30, 35, 36, atau 37: `0.brp`–`3.brp` di folder config, atau berkas per kamera (byte 0x205).
2. Berkas yang dipilih pengguna (byte 0x184).
3. Tabel menurut jenis lensa dan sensor, misalnya lensa 18 dengan sensor 2 → `param/1002A_225.brp`. Daftar lengkapnya
   ada di `VendorDefaults.kt`.
4. `param/origin.brp`.

Jalur `param/…` relatif terhadap `/system/etc/aw3603D/`. Tabel itu bagian dari firmware head unit, tidak ada di dalam APK.

Karena itu ekspor kita selalu memakai salah satu dari keempat pola tersebut.

### `360CarViewconfig`

Struct 0x670 byte. Yang diketahui antara lain:

| Offset | Tipe | Arti |
|---|---|---|
| 0x2a8 | int | skala tampilan atas (−120…20) |
| 0x2b4 | int | jenis garis lintasan (0–18) |
| 0x2b8, 0x2bc | int | warna dan jenis mobil |
| 0x408 | int | kecepatan maksimum |
| 0x40c, 0x40e | short | sudut setir maksimum, sudut roda maksimum (11–35) |
| 0x410–0x420 | int | tampilkan kecepatan, sudut roda, sein, tampilan setir, radar |

Bagian yang tidak dikenal, termasuk penyesuaian tampilan di awal berkas, disalin tanpa diubah.

### Pengaturan

SharedPreferences `Camera360` milik `com.ivicar.avm`. Kunci yang tidak ada berarti masih bawaan.

| Kunci | Tipe, bawaan | Arti |
|---|---|---|
| `AVM_LEFT_RIGHT_START` | bool, true | buka saat sein |
| `AVM_DOUBLE_FLASH_START` | bool, true | buka saat hazard |
| `AVM_DOOR_START` | bool, true | buka saat pintu terbuka |
| `AVM_RADAR_START_DISTANCE_VIEW` | int, −1 | buka bila rintangan lebih dekat dari sekian cm |
| `AVM_TURN_START_AVM_SPEED_LIMIT` | int, −1 | sein hanya di bawah kecepatan ini |
| `AVM_SPEED_CLOSE_VIEW` | int, −1 | tutup di atas kecepatan ini |
| `AVM_REVERSE_OUTPUT_DELAY_TIME`, `AVM_TURN_OUTPUT_DELAY_TIME` | int, 0 | jeda sebelum menutup, detik |
| `AVM_TRACK_REVERSAL` | bool, false | balik arah garis lintasan |

## Cara memeriksanya

- Letak titik per pola dihasilkan dengan menjalankan fungsi pembuatnya di emulator CPU (Unicorn).
- Delapan titik bawaan aplikasi asli cocok dengan model kamera kita dengan selisih rata-rata sekitar 1 piksel di
  keempat kamera. Itu hanya mungkin bila urutan titik, letak kain, dan arah sumbunya benar.
- Berkas hasil ekspor dibaca kembali oleh fungsi aplikasi asli: pemeriksa nilainya tidak mengubah satu byte pun, dan
  proyeksinya meleset paling jauh 0,7 piksel. Satu langkah, penyelesaian persamaan linear dengan OpenCV, diganti
  hitungan yang setara karena tidak bisa dijalankan di emulator itu.
