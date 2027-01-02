# 360viewer

Aplikasi kamera 360° untuk head unit Android mobil berbasis AC8257 (firmware HZBHD) yang memakai aplikasi
`com.ivicar.avm`. Aplikasi ini ditulis ulang dari nol: protokol kendaraan dan format berkas aplikasi asli
dipelajari lalu diimplementasikan sendiri. Tidak ada kode, gambar, pustaka, tabel lensa, atau lisensi dari
aplikasi asli di repositori ini.

> **Baru sebagian dicoba di mobil sungguhan.** Rinciannya ada di bagian [Status](#status).
> Gambar di layar hanya alat bantu; tetap lihat spion dan sekitar mobil.

| Sebelum kalibrasi | Sesudah kalibrasi tanpa kain |
|---|---|
| ![sebelum](docs/images/before.png) | ![sesudah](docs/images/after.png) |

Gambar di atas berasal dari adegan buatan komputer dengan kamera yang sengaja dipasang miring.

![model Ayla](docs/images/ayla.jpg)

Model Ayla digambar sendiri dari ukuran yang diambil di foto, bukan model 3D milik pihak lain; emblemnya digambar ulang
supaya mirip (merek milik pemiliknya). `./gradlew :preview:ayla` menghitung ulang modelnya. Modelnya direntangkan
mengikuti **Ukuran** di kalibrasi; bawaannya ukuran Ayla 1.2 R: 3,66 × 1,60 × 1,52 m, jarak sumbu roda 2,45 m. Selama
model Ayla dipilih, kalibrasi lama (sekali, saat pembaruan) dan hasil impor disesuaikan ke ukuran ini, termasuk posisi
keempat kameranya. Tombol **Ukuran Ayla 1.2 R** di jendela Ukuran mengisi angkanya kembali.

![sein kiri dan mundur](docs/images/lampu.jpg)

## Fitur

- Tampilan dari atas digabung dengan kamera depan, belakang, kiri, kanan, lebar, atau 3D yang bisa diputar.
- Garis lintasan mengikuti setir, tampilan sensor parkir, pintu, dan lampu sein.
- Lampu di model ikut menyala: sein berkedip (depan, belakang, spion) dan lampu mundur, dengan cahaya di aspal supaya terlihat juga dari atas.
- Pelat nomor sendiri di depan dan belakang: nomor, masa berlaku, hitam atau putih (Setelan → Tampilan). Hanya disimpan di perangkat.
- Model mobil Daihatsu Ayla 1.2 R (2017) oranye metalik, atau hatchback polos; tujuh warna, bisa transparan (Setelan → Tampilan).
- **Tampilan blind spot** saat sein menyala, dan deteksi kendaraan di samping belakang sebagai opsi (lihat [Blind spot](#blind-spot)).
- Terbuka sendiri saat mundur, sein, hazard, pintu terbuka, atau ada rintangan dekat (bisa diatur).
- **Kalibrasi tanpa kain**: posisi keempat kamera dihitung dari tekstur jalan.
- **Tukar config dengan aplikasi asli**: kalibrasi, tabel lensa, dan pengaturan lama bisa diimpor sekali tekan; hasil baru bisa diekspor.
- **Paket kalibrasi**: gambar keempat kamera dan config dalam satu zip, untuk dihitung di komputer lalu diimpor lagi (lihat [Paket kalibrasi](#paket-kalibrasi)).
- Perintah suara lewat broadcast yang sama dengan aplikasi asli.
- Mode demo tanpa kamera.

Tidak dibuat: perekam (DVR), foto dan video tabrakan, toko model mobil, dan aktivasi.

## Memasang

Ada dua versi APK, sudah jadi di folder [`build/`](build): `360viewer-system.apk` dan `360viewer-standalone.apk`. Keduanya bisa dipasang berdampingan dengan aplikasi asli.

| Versi | Kapan dipakai |
|---|---|
| `system` | Untuk head unit. Ditandatangani dengan kunci platform AOSP yang juga dipakai aplikasi asli, jadi mendapat hak sistem: kamera, sinyal mobil, dan folder config asli. |
| `standalone` | Untuk HP/tablet, atau kalau versi `system` ditolak. Bisa dipakai untuk mode demo. |

```sh
adb install build/360viewer-system.apk
```

Kalau muncul `INSTALL_FAILED_SHARED_USER_INCOMPATIBLE`, firmware Anda memakai kunci lain; pakai `standalone`.

### Menggantikan aplikasi asli

Selama aplikasi asli aktif, dia ikut terbuka saat mundur dan sein, dan kedua aplikasi berebut kamera. Nyalakan
*Setelan → Gantikan aplikasi 360 asli* (versi `system`; juga ditawarkan saat aplikasi dibuka). Aplikasi asli hanya
dinonaktifkan, tidak dihapus, dan config-nya tetap bisa diimpor. Langsung coba sambil parkir: injak rem, masukkan gigi
mundur, lalu nyalakan sein.

Pilihan ini diingat. Ada firmware yang mengaktifkan lagi aplikasi bawaannya setiap kali head unit menyala; aplikasi ini lalu
langsung menonaktifkannya lagi. Jadi untuk kembali ke aplikasi asli, pakai sakelar ini, bukan pengaturan Android.

**Matikan sakelar ini sebelum menghapus aplikasi ini.** Kalau terlanjur, aktifkan aplikasi asli lewat pengaturan
aplikasi Android atau `adb shell pm enable com.ivicar.avm`.

Langkah pertama setelah terpasang:

1. Buka aplikasinya, izinkan kamera. Kalau kalibrasi aplikasi asli ditemukan, Anda ditawari untuk memakainya.
2. Cek apakah tombol Depan/Belakang/Kiri/Kanan menampilkan kamera yang benar. Kalau tertukar, atur di
   *Setelan → Kamera*. Gambar yang terbalik seperti cermin juga diatur di situ.
3. Lakukan kalibrasi (lihat di bawah).
4. Di versi `standalone`, beri izin *tampil di atas aplikasi lain* supaya bisa terbuka sendiri saat mundur.

*Setelan → Diagnostik* menampilkan sinyal yang diterima dan bisa menirukan sinyal mobil.

### Memilih tampilan

Tombolnya berupa ikon di bawah gambar kamera; tahan sebuah tombol untuk melihat namanya. Tombol hilang sendiri setelah 5 detik dan langsung
hilang saat mundur. Ketuk mobil atau gambar kamera untuk memunculkannya lagi. Nama tampilan muncul sebentar setiap kali berganti.

Selain lewat tombol, tampilan bisa dipilih dengan mengetuk area di depan, belakang, kiri, atau kanan mobil di tampak atas. Ketuk area atau
tombol yang sama sekali lagi untuk tampilan keduanya: gambar kamera apa adanya (depan/belakang) atau sekitar roda (kiri/kanan).

Mode tiap tampilan diingat, juga sesudah head unit dimatikan dan saat mundur membuka tampilan belakang. Tampilan saat sein menyala punya
ingatan sendiri, jadi memilih tampilan roda saat parkir tidak menghilangkan tampilan blind spot. Saat Anda membuka aplikasi sendiri, yang
muncul adalah tampilan terakhir yang Anda pilih.

### Kartu navigasi

Selama ada rute, belokan berikutnya tampil di pojok gambar kamera: panah, jarak, jalan, dan waktu tiba. Ketuk kartunya untuk membuka
aplikasi navigasinya. Kartu tidak tampil saat mundur, dan bisa dimatikan di *Setelan → Kartu navigasi*.

- **CarPlay**: dibaca dari widget navigasi CarLink (atau DiPlay). Versi `system` menyambung sendiri; di versi `standalone`, ketuk
  *CarPlay* di setelan itu dan setujui dengan centang "selalu izinkan". Hanya muncul kalau aplikasi peta di iPhone mengirim arahnya
  ke mobil, seperti Apple Maps.
- **Google Maps di head unit**: dibaca dari notifikasinya. Ketuk *Google Maps* di setelan itu dan aktifkan "Kartu navigasi 360
  Viewer". Notifikasi aplikasi lain tidak dibaca. Ini bukan jalur resmi, jadi bisa berubah saat Maps diperbarui.

Kalau keduanya memandu, CarPlay yang tampil. CarLink membuang arahnya kalau iPhone diam 30 detik, misalnya di lampu merah; arah terakhir
lalu ditahan dan diredupkan, sampai 10 menit selama mobil diam. Tanpa kecepatan mobil (GPS belum dapat sinyal atau belum diizinkan), hanya sampai 1 menit.

### Kecepatan mobil

Kalau mobil tidak mengirim kecepatan ke head unit, aplikasi memakai GPS head unit: untuk *Lampu sein hanya di bawah* dan *Tutup di atas*,
dan untuk kartu navigasi. GPS hanya dinyalakan selama salah satunya membutuhkan, dan lokasinya tidak disimpan atau dikirim. Versi
`standalone` perlu izin lokasi: *Setelan → Kecepatan mobil dari GPS*. Di tempat tanpa sinyal GPS, kecepatan dianggap 0, jadi tampilan
tetap terbuka saat sein.

### Latar untuk AirCarLauncher

AirCarLauncher bisa memakai gambar kamera di sekeliling mobil sebagai latar, di belakang foto mobilnya dan dengan tepi yang memudar.
Izinkan lewat *Setelan → Latar untuk AirCarLauncher*; aplikasi lain tidak bisa mengambil gambarnya. Saat mundur, sein, atau 360 Viewer
dibuka, kamera langsung dipakai tampilan 360. Kalau **Auto 360** di launcher menyala, launcher sendiri yang menampilkan arah mundur
selama dia di depan; 360 Viewer tetap membuka layarnya kalau gambarnya tidak muncul di sana. Cara menyambungkannya dari sisi launcher ada di [docs/LATAR_LAUNCHER.md](docs/LATAR_LAUNCHER.md).

### Kamera siaga

Membuka kamera dari nol makan waktu satu sampai dua detik, dan selama itu gambarnya hitam. Karena itu kamera tetap siap di
latar belakang dan gambarnya diminta begitu sein atau mundur terbaca, sebelum tampilannya terbuka. Kalau dari keadaan siaga pun
gambarnya dua kali berturut-turut datang lebih dari 0,4 detik, aplikasi membiarkannya mengalir terus.

Kamera dilepas saat layar mati dan saat aplikasi lain memintanya; sesudah itu, pembukaan berikutnya bisa lambat satu kali. Siaga tidak bekerja selama
aplikasi asli masih aktif (lihat di atas) atau layanan latar belakang dimatikan. Bisa dimatikan di *Setelan → Kamera → Kamera siaga*.
*Setelan → Diagnostik*, baris `camera`, menunjukkan lama pembukaan terakhir.

### Tombol di head unit atau setir

Pilih **360 Viewer** sebagai *navigation app* (atau aplikasi tombol) di pengaturan head unit. Tekan sekali untuk membuka;
tekan lagi selagi tampil untuk kembali ke aplikasi sebelumnya. Dari layar Setelan atau kalibrasi, tekanan pertama
kembali ke tampilan 360. Ini berlaku untuk semua cara meluncurkan aplikasi, termasuk Tasker (*Launch App*).

## Blind spot

![tampilan blind spot](docs/images/blindspot.jpg)

**Tampilan.** Selama sein menyala, kamera sisi itu melihat ke samping belakang seperti spion. Garis di jalan menandai jalur
di samping mobil: merah sampai 1 m di belakang bemper, kuning sampai 3 m, hijau sampai 5 m. Ketuk tombol Kiri/Kanan untuk
pindah ke tampilan roda. Bisa dimatikan di *Setelan → Blind spot*; tampilan samping yang biasa lalu dipakai lagi.

**Deteksi (eksperimental, bawaan mati).** Selama sein menyala, aplikasi mencari kendaraan di samping mobil sampai beberapa
meter di belakang bemper: kuning berarti ada kendaraan di belakang samping, merah (dan dua bunyi pendek) berarti kendaraan ada di samping
atau sedang mendekat. Perlu kalibrasi, dan *Saat lampu sein menyala* harus aktif supaya tampilannya terbuka sendiri.

Cara kerjanya: semua yang diam bergerak mundur melewati mobil yang melaju. Titik di gambar yang tetap di tempatnya atau
maju berarti ikut melaju. Tidak perlu data kecepatan dari mobil, dan tidak ada gambar yang disimpan atau dikirim.

Batasnya:

- **Tidak ada peringatan bukan berarti aman.** Tetap cek spion dan menoleh.
- Jangkauannya pendek. Motor yang menyusul baru terdeteksi sekitar 1–2 m di belakang bemper, mobil sekitar 2–4 m. Kendaraan
  yang jauh lebih cepat terdeteksi terlambat.
- Gelap, hujan, dan lensa kotor bisa membuat kendaraan terlewat atau memicu alarm palsu. Kalau gambarnya terlalu gelap, aplikasi
  menulis bahwa deteksi tidak bekerja.
- Pagar jalan dengan tiang berulang dan bayangan yang tajam juga bisa memicu alarm palsu.
- Baru diuji dengan adegan buatan komputer, belum di jalan sungguhan.

Untuk mencobanya tanpa jalan: nyalakan *Mode demo* dan deteksinya, lalu tirukan sein di *Setelan → Diagnostik*.

## Kalibrasi tanpa kain

*Setelan → Kalibrasi tanpa kain*

1. Isi **Ukuran** dulu, terutama panjang dan lebar mobil serta tinggi keempat kamera dari tanah. Skala gambar
   berasal dari tinggi kamera.
2. Cari tempat kosong, rata, dan kering dengan tekstur yang terlihat: aspal, paving, kerikil. Lantai polos
   atau mengilap tidak bisa dipakai. Bersihkan lensa.
3. Tekan **Mulai jalan**, lalu maju (atau mundur) sekitar 4 meter sepelan orang berjalan. Pastikan ada yang
   mengawasi sekitar mobil.
4. Tunggu hitungannya selesai. Aplikasi menampilkan selisih di keempat sudut dan menandai sambungan yang belum
   bisa diandalkan. Bandingkan sebelum/sesudah, lalu simpan.

**Sempurnakan saat parkir** memperbaiki kalibrasi yang sudah ada tanpa menjalankan mobil. Ini cocok setelah
impor dari aplikasi asli, atau kalau spion sedikit bergeser.

Cara kerjanya: titik-titik jalan bergerak di gambar tergantung sudut kamera dan lensanya. Dari situ posisi
tiap kamera dihitung. Setelah itu petak jalan yang sama dicari di dua kamera yang bersebelahan, dan semua
kamera digeser bersama sampai gambarnya bertemu.

Kalau tidak berhasil, *Kalibrasi dengan kain* (empat alas hitam di sudut mobil) masih tersedia.

## Paket kalibrasi

Kalibrasi juga bisa dihitung di luar head unit, misalnya kalau hasil *Kalibrasi tanpa kain* belum memuaskan.

1. *Setelan → Ekspor paket kalibrasi*. Isi **Ukuran**, lalu tekan **Mulai jalan** dan maju sekitar 4 meter sepelan orang
   berjalan, seperti pada kalibrasi tanpa kain. **Ambil saat parkir** cukup untuk merapikan kalibrasi yang sudah lumayan.
2. Simpan paketnya ke USB. Isinya satu berkas zip: gambar asli keempat kamera, ukuran mobil, dan kalibrasi yang sekarang.
3. Hitung di komputer:

   ```sh
   ./gradlew :preview:package -Pfile=paket.zip -Pout=hasil && node preview/render.js hasil
   ```

   Selisih tiap sambungan dicetak, dan `before.png`/`after.png` menunjukkan gambarnya sebelum dan sesudah.
4. *Setelan → Impor config → Berkas zip*, pilih `360viewer-hasil.zip`.

Sekitar mobil terlihat di gambarnya, mungkin juga orang dan plat nomor. Aplikasi tidak mengirimnya ke mana pun, dan salinan
sementaranya dihapus saat layar itu ditutup.

`360viewer.json` di hasilnya menyimpan angka persis. Berkas untuk aplikasi asli di sebelahnya dibulatkan ke piksel, sehingga
sambungannya bisa bergeser sekitar 2 cm.

## Config aplikasi asli

### Impor

*Setelan → Impor config* memberi beberapa pilihan sumber:

| Sumber | Yang diambil |
|---|---|
| **Dari aplikasi asli di head unit ini** (perlu versi `system`) | kalibrasi dari `/bhd1/3603D`, tabel lensa dari `/system/etc/aw3603D/param`, dan pengaturan buka otomatis: sein, hazard, pintu, sensor parkir, batas kecepatan, jeda, arah garis setir |
| Berkas zip | hasil hitungan paket kalibrasi (lihat di bawah), atau config aplikasi asli yang di-zip |
| Folder pilihan, misalnya USB hasil menu *cadangkan* aplikasi asli | kalibrasi, dan tabel lensa kalau ada |
| Folder aplikasi ini | sama; untuk head unit tanpa pemilih berkas, isi lewat `adb push` ke `/sdcard/Android/data/com.viewer360.app.system/files/3603D/` |

Aplikasi asli harus tetap terpasang saat mengimpor; dinonaktifkan tidak apa-apa. Berkas APK-nya sendiri tidak berisi config,
jadi tidak ada yang bisa diimpor dari situ.

Sebelum dipakai, aplikasi menampilkan seberapa cocok titik-titik kalibrasinya. Kalau tabel lensa yang cocok tidak ada,
lensanya diperkirakan; lanjutkan dengan *Sempurnakan saat parkir*.

Berkas yang ditukar:

| Berkas | Isi |
|---|---|
| `360CarCalibconfig` | ukuran mobil, posisi kamera, titik kalibrasi |
| `360CarViewconfig` | hanya sudut roda maksimum dan tampilan radar; sisanya tidak diubah |
| `0.brp` … `3.brp` | tabel lensa tiap kamera |

### Ekspor

- Berkas lama disimpan dengan akhiran `.bak`. Tutup aplikasi asli sebelum mengekspor dan jalankan
  lagi sesudahnya; kalau tidak, ia bisa menimpa berkasnya.
- Untuk mengembalikan config lama, hapus akhiran `.bak` dari berkasnya dan hapus keempat `.brp` hasil ekspor.

## Membangun sendiri

Perlu JDK 17+ dan Android SDK 34.

```sh
scripts/platform-key.sh                 # sekali saja, untuk versi "system"
./gradlew :app:assembleRelease          # APK di folder build/
./gradlew :core:test                    # tes
./gradlew :preview:run --args="$PWD/preview/out" && node preview/render.js   # gambar pratinjau
```

| Modul | Isi |
|---|---|
| `core` | Kotlin murni: model kamera, kalibrasi, geometri, sinyal mobil, format config |
| `app` | Aplikasi Android: kamera, OpenGL, layar, layanan latar belakang |
| `preview` | Menjalankan perintah gambar yang sama di browser, tanpa perangkat Android |

Mencoba sinyal lewat adb:

```sh
adb shell "am broadcast -a com.percherry.roundadas.LOOK_AROUND_360_CAN --es gear_box '{\"type\":\"gear_box\",\"mode\":\"R\"}'"
adb shell am broadcast -a com.percherry.roundadas.LOOK_AROUND_360_CAN_SPEECH --ei car360cmd 59
```

## Status

Sudah diuji di komputer:

- Kalibrasi tanpa kain di adegan buatan: kamera miring sampai 9° dan lensa berbeda, sambungan yang tadinya
  meleset lebih dari 2 m menjadi di bawah 3 cm. Aspal sungguhan, bayangan, dan hujan belum diuji.
- Config: berkas hasil ekspor dibaca oleh kode mesin aplikasi asli yang dijalankan di emulator CPU. Pemeriksaannya
  menerima semua nilai, dan titik jalan muncul paling jauh 0,7 piksel dari tempat seharusnya.

Sudah diuji di emulator Android 9 (tanpa kamera dan sinyal mobil): kedua versi APK terpasang dan berjalan, gambar demo
tampil, dan versi `system` mengimpor kalibrasi, tabel lensa, serta pengaturan dari tiruan pemasangan aplikasi asli. Ekspor, impor balik, dan kalibrasi tanpa kain
dengan perjalanan buatan juga berhasil di sana.

Menggantikan aplikasi asli juga diuji di sana dengan pustaka GPIO tiruan: mundur dan sein membuka dan menutup tampilan,
juga sesudah sistem dimulai ulang.

Sudah terbukti di mobil sungguhan (laporan pengguna, versi `system`): terpasang, gambar kamera muncul, dan config
aplikasi asli bisa diimpor.

Belum terbukti di mobil:

- terbuka sendiri saat mundur dan sein setelah menggantikan aplikasi asli, dan arah garis setir (bisa dibalik di setelan);
- kecepatan hitungan kalibrasi di prosesor AC8257;
- paket kalibrasi dengan gambar kamera sungguhan (di emulator, ekspor, hitungan, dan impornya sudah berjalan dengan gambar demo);
- kalibrasi tanpa kain di aspal sungguhan;
- kamera siaga dengan kamera head unit (di emulator dengan kamera tiruan: dari 1–2 detik menjadi langsung ada gambar);
- deteksi blind spot: ketepatannya di jalan, dan kecepatan hitungannya di prosesor AC8257.

Rincian hasil bongkaran ada di [docs/REVERSE_ENGINEERING.md](docs/REVERSE_ENGINEERING.md).
