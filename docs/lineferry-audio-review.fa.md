# بررسی مسیر صوت و اتصال LineFerry Gateway

**مبنای مقایسه** — فایل `LineFerry-Gateway-30.apk`، بستهٔ `com.lineferry.android` نسخهٔ ۱٫۴٫۰ با کد ساخت ۳۰، `minSdk=28` و `targetSdk=34`. مبنای SBridge شاخهٔ `audio-routing` در commit `ef81dc9` است که ارسال ۲۰ میلی‌ثانیه‌ای را برای تماس واقعی دارد. تغییرات این بررسی روی شاخهٔ محلی `lineferry-audio` انجام شد.

SHA-256 فایل بررسی‌شده: `767ad8cef8365df4edb9a4fb49c3117d3941d4940c076a0b0f09b7788eeb859a`.

REA با JADX ۰٫۷٫۱، Manifest، فهرست کلاس‌های خود برنامه و متدهای محوری را خواند. اسکریپت‌های رسانه و کنترل داخل `assets/bridge.tgz` هم به‌صورت ایستا خوانده شدند. REA یک امضاکننده در بلوک v2 گزارش کرد و `apksigner` اعتبار آن امضا را برای این فایل تأیید کرد. خود APK و اسکریپت‌های داخل آن اجرا نشدند. رفتار روی مودم و کیفیت شنیداری به آزمایش دستگاه نیاز دارند.

## مسیر تماس و رسانه

```text
LineFerry
تماس سیم‌کارت → Telecom / InCallService → ارکستراتور تماس
صدا ↔ مسیر صوتی منتخب دستگاه ↔ RtpSession ↔ SIP/RTP موتور
موتور ↔ RTP محلی ↔ bridge.py ↔ UDP رمز‌شده ↔ آیفون
کنترل آیفون ↔ WebSocket محلی یا relay ↔ bridge.py

SBridge
تماس سیم‌کارت → RelayService → مذاکرهٔ آمادگی با Receiver
صدا ↔ مسیر دریافت/تزریق مودم ↔ helper احراز هویت‌شده روی loopback
helper ↔ Opus و AES-GCM در Sender ↔ کانال رسانهٔ BLE ↔ Receiver
کنترل تماس ↔ کانال امن کنترل BLE
```

در LineFerry، موتور SIP مسیرهای UDP و TLS دارد. `GatewayService`، G.722 را برای تنظیم پیش‌فرض کدک انتخاب می‌کند و PCMA نیز در مسیر رسانه پشتیبانی می‌شود. در شاخهٔ SIP، SRTP به فعال‌بودن تنظیم، TLS و وجود کلیدهای مذاکره‌شده وابسته است. شاخهٔ آیفون در اسکریپت bridge، RTP را با کلیدهای جدا برای هر جهت تماس و ChaCha20-Poly1305 حمل می‌کند. مسیر دوردست از آدرس relay اعلام‌شده، STUN و بسته‌های آغازین سکوت برای دسترسی UDP استفاده می‌کند. این دو لایهٔ رمزنگاری و دو مسیر را باید مستقل بررسی کرد. [RFC 3550](https://www.rfc-editor.org/rfc/rfc3550.html)

## مقایسهٔ یافته‌ها و تصمیم

| موضوع | LineFerry Gateway | مقایسه و تصمیم برای SBridge |
| --- | --- | --- |
| انتقال صدا | RTP/UDP روی IP، با مسیر مستقیم محلی و مسیر دوردست. برای شاخهٔ آیفون، bridge آدرس مقصد را پس از دریافت بستهٔ معتبر به‌روزرسانی می‌کند. | IP ظرفیت بیشتری برای جداسازی رسانه از کنترل فراهم می‌کند، با نیاز به دسترسی شبکه و مذاکره در هر دو سمت. افزودن آن به Sender به‌تنهایی مسیر قابل‌استفاده نمی‌سازد. Opus و BLE در این تغییر برای تماس فعلی استفاده می‌شوند. |
| تأخیر صف و بازیابی گفتار | `RtpSession` صف FIFO با ظرفیت ۱۲ بسته دارد، در سرریز از ابتدای صف حذف می‌کند، در playout هنگام افزایش طول صف یک مورد دیگر حذف می‌کند و در نبود ورودی سکوت می‌نویسد. در متد بررسی‌شده مرتب‌سازی صف با sequence دیده نشد. | Sender از قبل صف پنج‌جایگاهی، سکوت و fade در تزریق دارد. از LineFerry اصل حذف صدای عقب‌افتاده را گرفتیم و معیار را به سن هر فریم تغییر دادیم. کپی اندازهٔ صف RTP با cadence و بافرهای BLE مطابقت ندارد. |
| پاک‌سازی مسیر تماس | `RtpSession.stop` خاموش‌کردن مسیر HAL را پیش از انتظار برای workerها آغاز می‌کند. `CallOrchestrator` برای پروفایل‌های لازم با فاصلهٔ ۱۰۰ ms آماده‌شدن دوبارهٔ HAL را می‌سنجد و timeout پروفایل دارد. | توقف `AudioTrack` و `AudioRecord` در Sender قبل از انتظار برای workerها انجام می‌شود. آزادسازی منابع در `finally` است. در قطع IPC، socket زودتر بسته می‌شود تا نوشتن روی اتصال بسته بتواند برگردد. زمان آمادگی دوبارهٔ HAL باید روی دستگاه سنجیده شود. |
| تنوع دستگاه و مسیر صوتی | `DeviceProfile` برای برخی مسیرها نرخ، تأخیر، gain و ترتیب شروع ضبط و پخش را تعیین می‌کند. `CallStream.openRecord` حالت redirect، downlink و voice call را دارد. مسیرهای root PCM نیز وجود دارند. | SBridge از مسیرهای استخراج و تزریق Android، دو حالت Normal و Redirect، و آزمایش هدایت‌شده استفاده می‌کند. افزودن مسیر سخت‌افزاری تازه به نمونهٔ واقعی همان مدل و ROM نیاز دارد. نام پروفایل و اعلان مجوز شاهد سازگاری دوطرفه نیست. [AOSP AudioManager](https://android.googlesource.com/platform/frameworks/base/%2B/c03ab432b762d16b20fd5f9366ebb9207be76820/media/java/android/media/AudioManager.java) |
| وضعیت، شماره‌گیری و DTMF | `GsmCallService` یک `InCallService` است، callback از شیء Telecom `Call` می‌گیرد و DTMF را در مسیر مربوط از `Call.playDtmfTone` به تماس می‌دهد. شاخهٔ RTP رویداد telephone-event را هم پردازش می‌کند. | داشتن شیء تماس، وضعیت برقراری تماس و DTMF شبکه را دقیق‌تر در دسترس می‌گذارد. برای Sender فعلی، افزودن نقش شماره‌گیر سیستم یک تغییر محصول است. کنترل فعلی و DTMF صوتی حفظ شد. [Android InCallService](https://developer.android.com/reference/android/telecom/InCallService) · [RFC 4733](https://www.rfc-editor.org/rfc/rfc4733.html) |
| بازیابی اتصال | `GatewayService` تغییر شبکه، IP و از دست رفتن ثبت SIP را رصد می‌کند. در callback بررسی‌شده در تماس جاری از reconnect خودکار صرف‌نظر می‌کند. bridge نیز کنترل شبکه و رسانه را جدا نگه می‌دارد. | وضعیت شبکه و آمادگی رسانه باید دو وضعیت مستقل بمانند. Sender اکنون آمادگی Receiver و مسیر تلفنی را جدا می‌سنجد و تغییر شبکه را از BLE کنترل می‌کند. بازیابی ثبت SIP به همان مسیر IP وابسته است. [قرارداد SBridge](protocol-v1.md) |
| عیب‌یابی | `RtpSession.timeoutLoop` شمار بسته، افت، trim، underrun، سطح سیگنال و مسیر ضبط را گزارش می‌کند. | Sender از قبل شکاف توالی و زمان صف BLE را ثبت می‌کند. اکنون انقضا قبل از helper، انقضای PCM در helper، سرریز صف PCM و underrun گزارش‌شده توسط `AudioTrack` نیز قابل تفکیک‌اند. |

## تغییرات اجراشده در Sender

۱. **پیش از decode و ارسال IPC.** زمان دریافت بستهٔ میکروفون از ساعت monotonic Sender گرفته می‌شود. ورودی که در صف decode یا تا نوبت نوشتن IPC به ۱۰۰ ms رسیده، حذف می‌شود. شمار حذف در گزارش پایان جریان BLE ثبت می‌شود. عدد ۱۰۰ ms از زمان صف زندهٔ موجود SBridge می‌آید. [CallAudio.kt](../android/app/src/main/java/app/sbridge/android/CallAudio.kt)

۲. **پیش از تزریق در helper.** PCM هنگام دریافت timestamp محلی می‌گیرد. فریم‌های با سن ۱۰۰ ms یا بیشتر پیش از قضاوت دربارهٔ ذخیرهٔ سه‌فریمی حذف می‌شوند. در نتیجه یک فریم مانده نمی‌تواند به‌تنهایی شروع تزریق را جلو بیندازد. رفتار پرکردن شکاف با سکوت و fade از همان مسیر موجود استفاده می‌کند. سن در این دو مرحله جداگانه اندازه‌گیری می‌شود. جمع این اعداد سقف تأخیر تماس، زمان تحویل BLE، جریان TCP یا بافر HAL را تعیین نمی‌کند. [AudioBridge.kt](../android/app/src/main/java/app/sbridge/android/AudioBridge.kt) · [CallAudioServer.kt](../android/app/src/main/java/app/sbridge/android/CallAudioServer.kt)

۳. **پایان تماس و مشاهده‌پذیری.** بعد از توقف مسیر و پیش از انتظار برای workerها، هر دو stream سخت‌افزاری متوقف می‌شوند. `AudioTrack` می‌تواند هنگام توقف یا pause یک write در حال اجرا را کوتاه برگرداند و worker از قبل وضعیت جریان را دوباره بررسی می‌کند. گزارش helper برای جداکردن سرریز، انقضا و underrun فقط شمارنده‌ها را ثبت می‌کند. [CallAudioServer.kt](../android/app/src/main/java/app/sbridge/android/CallAudioServer.kt) · [Android AudioTrack](https://developer.android.com/reference/android/media/AudioTrack)

## بررسی ساخت و آزمون تماس

- `:app:testDebugUnitTest` و `:app:assembleDebug` موفق بودند. ۸۴ تست پاس شد و امضای APK آزمایشی Sender با `apksigner` بررسی شد. تست جدید مرز ۱۰۰ ms، ترتیب نمونه‌های تازه و خارج‌کردن فریم منقضی از ذخیرهٔ شروع را بررسی می‌کند. [CallAudioTest.kt](../android/app/src/test/java/app/sbridge/android/CallAudioTest.kt)
- برای سنجش اثر روی مودم، همان Sender و Receiver را روی دو build مقایسه کنید. ورودی و خروجی سیم‌کارت را در Normal و Redirect بررسی کنید، سپس تماس پشت‌سرهم، رفت‌وبرگشت به صدای Sender و یک قطع کوتاه BLE را تکرار کنید. معیارها زمان تا شنیدن نخستین صدا در هر جهت، برگشت صدای گوشی، نشنیدن گفتار کهنه بعد از وصل‌شدن و شمار انقضا و underrun هستند. این تماس‌های سخت‌افزاری در این بررسی اجرا نشده‌اند.
- اگر انتقال IP در دستور کار قرار بگیرد، آزمایش کوچک آن به Sender و یک Receiver با مذاکره روی کانال امن فعلی، UDP احراز هویت‌شده روی LAN، و مسیر برگشت به BLE نیاز دارد. سنجش LAN مسیر مقایسهٔ مستقیم ظرفیت و تأخیر است. TURN و push پروژهٔ جداگانه‌ای برای دسترسی دوردست هستند.

## شواهد قابل بازبینی REA

| شواهد | شناسه |
| --- | --- |
| Manifest و هویت بسته | `ev_bf972cf5a22aa0f080d02c74386057d75d593483bc0fd43d673c49d63c3f13ec` |
| بلوک امضای v2 | `ev_787d37553b4ee0d380edd9bde6e93f0b32c7be39a3de1d38968ea5d8e781cb17` |
| `GsmCallService.onCallAdded` | `ev_b4ca176b042920b86e87b04b5b670742e99252ad3163746c36bddfdb85a505a5` |
| `CallStream.openRecord` | `ev_eeafe8386db1d12b986c510491df42b851d367c9e6c588cd4cc4f19e294f0cac` |
| `CallOrchestrator.startRtp` | `ev_59e05ecc05bb715352c45ac6aeb9a5107992a87d12c2adfa6e237ce192cda5e9` |
| `RtpSession.playbackLoop` | `ev_2792b3ad1cde55eef6d3dddc1ebf0b5c4e40125cab06a2888423441c10c8172b` |
| `RtpSession.stop` | `ev_88344fe51a273dcc93765b185d06000fc9f8d8b14b045cc94cf9cd79e51a2e70` |
| `CallOrchestrator.waitForAudioHalDrain` | `ev_42ccb74f8521ad2eb2e0dde1c6a6ef60caef680d877504df3ab81ea65f74d20c` |
| SHA-256 آرشیو `assets/bridge.tgz` | `292bf4d28dec8bddae131ac82554f6df8fb4d69a87e80546a2a1b29643e8e84a` |
