# 🎤 Voice Agent (Android)

Floating icon se bolo, phone kaam kar deta hai. Groq API + Hybrid search (BM25 + fuzzy) + feedback se seekhta hai.

## APK kaise banaye (GitHub se)
1. Ye folder GitHub repo me push karo (branch `main`).
2. GitHub → **Actions** tab → "Build APK" chalega (3-5 min).
3. Run khulo → neeche **Artifacts** → `VoiceAgent-debug-apk` download → zip kholo → `app-debug.apk` phone me install karo.

(Android Studio se bhi khul jayega: File → Open → ye folder → Run.)

## Pehli baar setup (app ke andar)
1. Groq key daalo → Save
2. "Mic, Call, Contacts, Notification allow"
3. "Overlay allow"
4. (Optional) Accessibility ON, sirf WhatsApp me Send dabane ke liye.
   Agar grey ho: App info → 3-dot menu → "Allow restricted settings".
5. ▶ Start → floating 🎤 icon dikhega.

## Icon ka use
- Tap = bolna shuru, dobara tap = bolna khatam
- Soch ya action ke time tap = turant STOP
- Drag karke kahin bhi rakh sakte ho
- Kaam ke baad 👍 / 👎 dabao. Isse next time ka order sudharta hai.

## Kya kya hota hai
open_app, youtube_play, music_play, media_control, make_call, send_sms, whatsapp_send,
set_alarm, set_timer, flashlight, volume, navigate, open_camera, open_settings,
playstore_search, system_action. Nayi cheez jodni ho to `app/src/main/assets/functions.json`
me card jodo aur `ActionExecutor.kt` me function likho.

## Banking apps
- Banking/payment app kholta nahi (naam + package dono check).
- Accessibility service system level par sirf WhatsApp tak limited hai
  (`res/xml/accessibility_service_config.xml`), banking screen dekh hi nahi sakti.

## Privacy
History aur feedback sirf phone ke andar (SQLite). Screen ka text kahin save nahi hota.
Groq ko sirf aapka bola hua text aur top 5 function cards jate hain.
