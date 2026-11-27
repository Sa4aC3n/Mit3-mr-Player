# Mit3'mr Player (ميت غمر بلاير) — Universal Offline Pharaonic Media Player for Android

مشغل وسائط شامل (صوت وفيديو) لنظام أندرويد بتصميم **فرعوني ملكي (Pharaonic Royal Glassmorphism)** مبني على معمارية **OpenPlayer** ومزوّد بمحرك **AndroidX Media3 ExoPlayer + Bundled Jellyfin FFmpeg Native (`libffmpegJNI.so`) + LibMPV (`libmpv.so` / `libavcodec.so`)** ومعالج صوتي برمجي حقيقي **10-Band Biquad PCM DSP (`DspAudioProcessor`)** ليعمل **100% بدون إنترنت** ويشغل أكثر من **89 صيغة وامتداد** للصوت والفيديو والترجمة بدون الحاجة لأي حزم كودك خارجية.

## ملف الـ APK الكامل الجاهز للتثبيت
- **المسار:** [`dist/Mit3mr-Player-Android-1.0.2.apk`](dist/Mit3mr-Player-Android-1.0.2.apk)
- **الحجم:** `24.54 MB` (يتضمن كافة مكتبات فك التشفير الأصلية `.so` لمعماريتي `arm64-v8a` و`armeabi-v7a`)
- **التوقيع الرقمي:** `APK Signature Scheme v2 + v3 Verified`
- **بصمة الملف (`SHA-256`):** `8f2c23e3fbb3e0ace345ed687c881b501a3f097ee84732f50681f73ecde9c645`

## المكتبات الأصلية المدمجة داخل الـ APK (`lib/arm64-v8a` & `lib/armeabi-v7a`)
- `libffmpegJNI.so` (Media3 FFmpeg Native Audio Decoder)
- `libmpv.so` & `libplayer.so` (LibMPV Native Engine)
- `libavcodec.so`, `libavformat.so`, `libavfilter.so`, `libavutil.so`, `libavdevice.so`, `libpostproc.so`, `libswresample.so`, `libswscale.so` (Full FFmpeg Native Suite)

## طريقة البناء والتشغيل والاختبار
```powershell
.\build.ps1
```
أو مباشرة عبر Gradle:
```powershell
.\gradlew.bat assembleRelease testReleaseUnitTest
```
