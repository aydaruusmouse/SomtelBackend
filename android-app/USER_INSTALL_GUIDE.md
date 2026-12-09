# Suge — User install & setup guide

Share this with anyone installing Suge from a link (Google Drive, WhatsApp, etc.).

**Important:** Suge is installed as an APK file, not from Google Play. Android requires a few extra steps the first time. This is normal and only needs to be done once per phone.

---

## What you need before you start

- Android phone (Android 8 or newer; tested on Tecno / Infinix)
- APK file from your admin (link or file)
- **Phone number**, **password**, and **license key** from your admin
- Mobile data or Wi‑Fi (for sign-in)

---

## Part 1 — Install the app

### Step 1: Download the APK

1. Open the link your admin sent (Google Drive, WhatsApp, etc.).
2. Download the file (name ends with `.apk`, e.g. `app-release.apk`).
3. Wait until the download finishes.

**Tip:** Save to **Downloads**, then open the file with the **Files** app (not only inside WhatsApp).

### Step 2: If Google Play Protect blocks install

You may see: **“App blocked to protect your device”** with only **Got it**.

Do this:

1. Open **Google Play Store**
2. Tap your **profile** (top right)
3. Tap **Play Protect**
4. Tap **Settings** (gear icon)
5. Turn **OFF** — **“Scan apps with Play Protect”**
6. Install the APK again
7. After install, you can turn Play Protect back **ON** (optional)

### Step 3: Allow install from your downloader

If asked to allow unknown apps:

1. **Settings → Apps → Special app access** (or **Install unknown apps**)
2. Choose **Files**, **Chrome**, or **WhatsApp** (whichever you used to open the APK)
3. Allow **Install unknown apps**

### Step 4: Install

1. Open **Files → Downloads**
2. Tap the **Suge** APK
3. Tap **Install**
4. Tap **Open** when done

---

## Part 2 — Sign in

1. Open **Suge**
2. Enter:
   - **Phone number** (from admin)
   - **Password** (from admin)
   - **License key** (from admin)
3. Tap **Sign in**

### If sign-in fails

| Message | What to do |
|--------|------------|
| **Activation limit reached** | Contact admin to reset your device slot or increase allowed phones |
| **Invalid credentials** | Check phone number and password |
| **Invalid license key** | Check the key; it must match your account |
| **License verification failed** | Ask admin for the latest APK (v1.3 or newer) |
| **Could not reach server** | Turn on internet; try again |

---

## Part 3 — Enable Accessibility (required for USSD PIN)

Suge needs **Accessibility** to type your PIN in the carrier USSD menu.  
Because you installed from a link (not Play Store), Android blocks this until you complete **3 steps once**.

### Step 1 — Trigger the block (once)

1. Open **Suge → Configure** (bottom menu)
2. Turn on **“Enter PIN via Accessibility”** if it is off
3. Open **Settings → Accessibility** on the phone
4. Find **Suge** (under Downloaded apps)
5. Try to turn **Suge ON**
6. You will see **“App was denied access”** or **“Restricted setting”**
7. Tap **Close** / **OK**
8. Press **Back**

You may see **“Controlled by restricted setting”** under Suge — that means Step 1 is done.

### Step 2 — Allow restricted settings (most important)

1. **Settings → Apps → See all apps** (or **App management**)
2. Tap **Suge**
3. On the **App info** screen, tap **⋮** (three dots, **top right**)
4. Tap **Allow restricted settings**
5. Enter your **phone PIN**, **password**, or **fingerprint**
6. Press **Back**

**Infinix / Tecno:** If you do not see ⋮, try **long-press the Suge icon → App info → ⋮**.

**Alternative:** On the “App was denied access” popup, tap the green link **“Learn how to allow access”** and follow the phone’s instructions.

### Step 3 — Turn Suge ON

1. **Settings → Accessibility**
2. **Suge → ON**
3. Tap **Allow** on the warning screen

In Suge, **Configure** should show: **Accessibility: ON**

---

## Part 4 — Battery (recommended on Tecno / Infinix)

So the phone does not stop Suge in the background:

1. **Settings → Apps → Suge**
2. **Battery** (or **Battery usage**)
3. Choose **Unrestricted** (or **Don’t optimize**)

---

## Part 5 — Configure the app

1. Open **Suge → Configure**
2. Set:
   - **Service PIN** — your ZAAD / carrier PIN
   - **Bank PIN** — if you use send-money steps
   - **SIM** — the SIM you use for USSD
3. Turn on **Enter PIN via Accessibility (USSD dialog)** if not already on
4. Tap **Save configuration**

Default balance step is usually `*222#` (adjust with admin if your network differs).

---

## Part 6 — Start the monitor

1. Open **Suge → Home**
2. Allow **Phone** and **Notification** permissions if asked
3. Tap **Start monitor** (or **Start serving**)

You should see a persistent notification when the monitor is running.

---

## Quick checklist

- [ ] APK installed (Play Protect off during install if needed)
- [ ] Signed in with phone + password + license key
- [ ] Step 1: Saw “App was denied access” once
- [ ] Step 2: **Allow restricted settings** in Suge App info (⋮)
- [ ] Step 3: Suge ON in Accessibility
- [ ] Battery → Unrestricted
- [ ] PIN saved in Configure
- [ ] Monitor started from Home

---

## Reinstalling or new phone

- **Uninstalling** and installing again may count as a **new device** for your license.
- If login says **“Activation limit reached”**, contact your admin to **reset device activations**.
- You must do **Part 3 (Accessibility)** again after a fresh install.

---

## Support

Contact your admin with:

- Phone model (e.g. Infinix X6851)
- Android version
- Screenshot of any error message
- Whether Accessibility shows **ON** in Configure

---

*Suge (com.sarif.auto) — balance monitor for ZAAD / USSD on your device.*
