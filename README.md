# Kemudi

**Android Auto pada skrin CarbitLink, guna kabel USB.** Tak perlu dongle. Android Auto berjalan pada phone, dan Kemudi hantar paparannya ke skrin kereta.

## Download

**[Download APK Kemudi 0.11.1](https://kemudi.muhdnaqib.my.id/muat/kemudi-0.11.1.apk)** (2 MB, Android 10 ke atas)

Tekan link, buka fail yang turun, kemudian benarkan pemasangan dari browser. Code dalam repo ini sudah 0.12.3, jadi pembaikan terbaru belum ada dalam APK ini.

SHA-256: `1984dc96b7e60c3af0381ca5a039b2fe4cf93dacdea3cd829f88961b1a5730e9`

## Ciri-ciri

- Android Auto penuh pada skrin kereta, dengan sentuhan
- Lagu diperlahankan masa Maps bercakap, lepas tu naik semula ([masih ada bug](#bug-belum-selesai-bunyi-clash))
- Mikrofon untuk Google Assistant
- Pilihan kualiti video: Auto, Sharp atau Smooth
- Mod malam untuk peta (7 malam hingga 7 pagi, ditentukan semasa kabel dicucuk)
- Laporan ralat terus dari app

## Keperluan

| Perkara | Butiran |
|---|---|
| Phone | Android 10 atau lebih baru |
| App | [Android Auto](https://play.google.com/store/apps/details?id=com.google.android.projection.gearhead) |
| Kereta | Head unit CarbitLink |
| Kabel | Kabel USB **data** (bukan cas sahaja) |

Pernah dijalankan pada **Proton Saga MC2**. Kereta lain, termasuk Perodua Smart Link, belum diuji.

## Cara pasang (sekali sahaja)

Tab **Setup** dalam app tunjuk langkah yang sama.

**1. Hidupkan developer mode Android Auto**
- Buka Android Auto, pergi ke Settings.
- Scroll ke bawah sekali, tekan **Version** 10 kali, kemudian **OK**.

**2. Start head unit server**
- Dalam Android Auto, tekan tiga titik di atas kanan.
- Tekan **Start head unit server**. Biarkan notifikasinya.
- **Ulang langkah ini setiap kali phone restart.**

**3. Pair Bluetooth kereta**
- Untuk bunyi lagu dan panggilan. Tanpanya, bunyi keluar dari speaker phone.

**4. Benarkan mikrofon**
- Tekan **Allow** bila diminta.

**5. Cucuk kabel**
- Bila phone tanya app mana nak dibuka, pilih **Kemudi**.
- Peta Android Auto akan keluar pada skrin kereta dalam beberapa saat.

## Masalah biasa

| Masalah | Cuba |
|---|---|
| App lain yang terbuka bila cucuk kabel | App info app tersebut > **Open by default** > clear, kemudian cucuk semula |
| "Android Auto is off" | Start head unit server, kemudian cabut dan cucuk semula kabel |
| "Android Auto is stuck" | Force stop Android Auto, buka semula, start server, cucuk semula |
| Tiada bunyi di speaker kereta | Sambung Bluetooth kereta |
| Bateri menyusut walaupun dicucuk | Tutup skrin phone. Port USB kereta selalunya bagi kuasa rendah |

Masalah lain: dalam app, pergi ke **Help > Send report**.

## Bug belum selesai: bunyi clash

**Bunyi masih clash bila lagu dan Maps berbunyi serentak.** Dah beberapa kali dibaiki, tapi masih belum selesai dalam 0.12.3.

**Siapa ada idea, tolong bantu.** Buka [Issue](https://github.com/muhdnaqib123/kemudi-public/issues) atau hantar Pull Request. Idea tanpa code pun boleh.

Yang dah dicuba:

- Perlahankan lagu (ducking) masa Maps bercakap, termasuk senyapkan terus
- Tak buang audio dalam queue bila lagu pause
- Satu thread sahaja yang main, tulis dan stop setiap track
- Kekalkan audio focus pada lagu lepas Maps habis bercakap

Tempat nak mula, dalam `app/app/src/main/java/my/kemudi/aa/`:

| Fail | Kerja |
|---|---|
| `AudioPump.kt` | Queue dan turutan main setiap stream |
| `AudioFocus.kt` | Jawapan kepada permintaan audio focus Android Auto |
| `AaSession.kt` | `AudioOut`: AudioTrack, ducking dan route ke Bluetooth |

Kalau kau kena bug ni juga, bagitau model phone, versi Android, model kereta, dan bila ia berlaku.

## Build sendiri

Perlu Android SDK.

```
cd app
./gradlew testDebugUnitTest assembleDebug
```

APK terhasil di `app/app/build/outputs/apk/debug/`.

## Hubungi

Dibangunkan oleh **Muhd Naqib**.

- Portal: [portal.muhdnaqib.my.id](https://portal.muhdnaqib.my.id) (API AI)
- Web: [muhdnaqib.my.id](https://muhdnaqib.my.id)
- Threads: [@naqibstagram](https://www.threads.com/@naqibstagram)
- Telegram: [@Muhdnaqib_aibot](https://t.me/Muhdnaqib_aibot)

Suka app ni? Sokong melalui **Settings > Support development** (DuitNow QR).

## Fork dan kredit

Boleh fork dan ubah suai, **asalkan letak kredit kepada Muhd Naqib** dan link ke repo asal: https://github.com/muhdnaqib123/kemudi-public

Contoh: `Berdasarkan Kemudi oleh Muhd Naqib (https://github.com/muhdnaqib123/kemudi-public)`

Kebenaran ni untuk code Kemudi sahaja. Sijil, font dan ikon pihak ketiga ikut terma pemilik asal masing-masing.

## Nota

- `assets/aa/` mengandungi sijil dan key head unit Android Auto yang diterbitkan oleh projek aasdk. Ia bukan milik Kemudi, dan Google boleh menyekatnya bila-bila masa.
- Kemudi bukan produk Google, Carbit atau mana-mana pengeluar kereta, dan tidak disahkan oleh mereka.
- Jangan ubah tetapan app semasa memandu.
