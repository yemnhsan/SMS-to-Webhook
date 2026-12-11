# Payment & Web Gateway (SMS ↔ Website)

Lightweight, security-hardened, open-source Android app + optional companion server that works in **both directions**:

1. **Phone → Server (Outbound SMS Gateway)**: Listens for mobile-money payment SMS (bKash, Nagad, Rocket, Upay, or custom/all SMS), queues locally in Room with fingerprint dedupe, and POSTs to your webhook with exact-byte HMAC-SHA256 signing + nonce replay protection + automatic retries.
2. **Website → Phone (Inbound Website Form Inbox)**: Connects to **any website** (portfolio contact form, client contract form, quote/booking form, static HTML, React/Next.js, WordPress, or your own backend API) so whenever a visitor submits a form, it shows up directly on your phone with instant notifications, structured custom fields, search/filters, and one-tap Email/Call/Copy actions!

No account, no Play Store dependency — install the APK and point it at your server or website API.

## Direct App Download (v2.0.0)

**[Download SMSPaymentForwarder-v2.0.0.apk](https://github.com/feehabcore/sms-to-sky-webhook/releases/download/v2.0.0/SMSPaymentForwarder-v2.0.0.apk)**

Release page: https://github.com/feehabcore/sms-to-sky-webhook/releases/tag/v2.0.0

---

## Security Highlights

- **Strict HTTPS by default** (`network_security_config.xml` uses system CAs only; cleartext HTTP restricted to `localhost` / `127.0.0.1` / `10.0.2.2` for local dev, plus an app-level **Require HTTPS** toggle)
- **Exact-Byte HMAC-SHA256 + Replay Protection**: Signs `"{timestamp}.{rawJsonBody}"` over the exact `RequestBody` bytes with `X-Nonce` + server-side replay guard and constant-time token comparison (`crypto.timingSafeEqual`)
- **Hardware-Backed Encrypted Storage**: API tokens and HMAC secrets are stored in Android `EncryptedSharedPreferences` (AES-256-GCM)
- **Biometric / Device PIN App Lock** & **Screen Security (`FLAG_SECURE`)** to block screenshots and recents previews
- **Server Protection**: Security headers, 100 KB payload limits, per-IP rate limiting, and honeypot (`_gotcha`) spam filtering on public website forms

---

## Website → Phone: Connect Any Website Form in 30 Seconds

### Option A: Using the included companion `server/`
1. Start the server (`cd server && npm run seed && npm run dev`) — or create a form channel via `POST /admin/channels`.
2. In the Android app → **Settings → Website Form Inbox**, set:
   - **Website Inbox API URL**: `https://your-server.com/inbox/submissions`
   - **Auth Mode**: `HMAC` (uses your device API token & HMAC secret; automatically enables real-time SSE streaming over `/inbox/stream`!)
   - **Public Form POST URL**: `https://your-server.com/forms/submit/<your_channel_key>`
3. On your website (e.g. contact or contract form), POST JSON or standard HTML `<form>` data:

```html
<form action="https://your-server.com/forms/submit/YOUR_CHANNEL_KEY" method="POST">
  <input name="form_name" type="hidden" value="Contract Form" />
  <input name="_gotcha" style="display:none" />
  <input name="name" placeholder="Your Name" required />
  <input name="email" type="email" placeholder="Email" required />
  <input name="phone" placeholder="Phone" />
  <input name="budget" placeholder="Budget" />
  <textarea name="message" required></textarea>
  <button type="submit">Submit</button>
</form>
```

Or via `fetch()` from React / Next.js / Vue:

```js
await fetch("https://your-server.com/forms/submit/YOUR_CHANNEL_KEY", {
  method: "POST",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({
    form_name: "Contract Inquiry",
    name,
    email,
    phone,
    budget,
    timeline,
    message
  })
});
```

Every custom field (budget, timeline, project type, etc.) is preserved and displayed cleanly in the phone's **Submission Details** screen!

### Option B: Connect directly to your existing website's API
Point **Website Inbox API URL** directly at your own backend endpoint (e.g., `https://your-site.com/api/submissions`) and choose **Auth Mode** (`BEARER`, `API_KEY`, `HMAC`, or `NONE`). The app automatically parses JSON arrays or `{ submissions / data / items / messages: [...] }` responses.

---

## Outbound SMS Webhook Protocol

`POST` JSON to your configured URL with headers:

- `X-Api-Token`
- `X-Device-Id`
- `X-Timestamp` (epoch milliseconds)
- `X-Nonce` (random UUID per request)
- `X-Signature` = `hex(HMAC-SHA256(secret, "{timestamp}.{rawJsonBody}"))`

---

## Project Layout

```
android/   # Android app (Kotlin, Material 3, Room, WorkManager, Biometric, OkHttp/SSE)
shared/    # Shared TypeScript types & constants
server/    # Optional self-hosted Node/Express webhook + website form inbox server
```

## Build from Source

### Server
```bash
cd shared && npm install && npm run build
cd ../server && npm install && npm run build
npm run seed
npm start
```

### Android App (JDK 17, Android SDK 34)
```bash
cd android
./gradlew.bat testDebugUnitTest assembleDebug
# or for release:
./gradlew.bat assembleRelease
```

Min Android: **8.0 (API 26)**

## License

MIT — see [LICENSE](LICENSE)
