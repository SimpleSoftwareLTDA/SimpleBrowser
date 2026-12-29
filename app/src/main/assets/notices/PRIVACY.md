### Privacy policy ###

**Last updated:** December 26, 2026

This policy describes how **Simple Browser** (“the application”) handles information. The application is open-source software. Simple Browser is a fork of [TV Bro](https://github.com/truefedex/tv-bro), originally written by **Fedir Tsapana**, and is maintained by **SimpleSoftware**. The contributors of this fork are listed on its [GitHub contributors page](https://github.com/SimpleSoftwareLTDA/SimpleBrowser/graphs/contributors).

---

#### Information the application collects ####

The current version of the application **does not collect personal data** and **does not transmit analytics or usage data** from your device to us or to third-party analytics services as part of the app’s own behavior.

#### Earlier versions ####

**Older releases** of the application may have included **Firebase Crashlytics** (or similar crash-reporting tooling) that could send **crash diagnostics** to Google’s infrastructure. Those reports, when enabled, were handled under Google’s terms and privacy practices applicable at the time. If you use an old build, consult that build’s documentation or source to confirm what was included.

#### Phone-to-TV sync ####

The optional phone-to-TV sync feature transfers tabs, bookmarks, and files **directly over your local network** using an encrypted connection (AES-GCM). Pairing links use a URL fragment (`#...`) so the pairing secret and local address are **not sent to our web servers**. Pairing keys are wrapped by a non-exportable key in the Android keystore, so a backup restored on another device cannot recover them.

#### Websites you visit ####

Simple Browser is a **web browser**. When you browse the internet:

- **Websites, networks, and services you use** may collect, store, and process data according to **their own** privacy policies and practices.
- **Your device, ISP, DNS provider, and other intermediaries** may see network activity when you load pages or use online services.
- **Using the web can be risky.** You may expose passwords, payment details, location, or other sensitive information if you enter them on untrusted sites or over insecure connections.

You are responsible for choosing which sites you trust and what information you share online.

#### Microphone and voice input ####

Simple Browser requests the **microphone** (`RECORD_AUDIO`) permission only when you start voice input or when a website requests audio capture:

- **Voice search and dictation:** Audio captured during in-app voice input is sent directly to the **speech recognition service configured on your device** (for example, Google's speech service) under that provider's privacy policy. SimpleSoftware does not receive, store, or log voice audio or transcriptions. Listening stops when the app leaves the foreground (`ON_STOP`).
- **Websites:** Pages loaded in the system WebView may ask for microphone or camera access (for example via `getUserMedia`). Simple Browser prompts you with the requesting site's origin before allowing access and lets you revoke granted session permissions from site settings or by clearing site data.

#### Incognito mode ####

The application offers an **incognito** (or similar) mode that provides a **temporary, isolated space** for **local site data** (such as cookies and storage used by websites while that mode is active). That local data is intended to be **removed when you leave incognito mode**.

**Incognito mode does not guarantee anonymity or privacy.** It does not hide your activity from websites, your network operator, or other parties that may observe traffic. It is not a substitute for careful behavior on the web.

#### Children ####

The application does not knowingly collect personal information from children. Parents and guardians should supervise minors’ use of any web browser.

#### Changes to this policy ####

We may update this policy from time to time. The **“Last updated”** date at the top will change when we do. Continued use of the application after changes means you accept the revised policy.

#### Contact ####

For privacy-related questions about this project, you may open an issue in the Simple Browser repository:  
https://github.com/SimpleSoftwareLTDA/SimpleBrowser/issues

---

*This document is provided for transparency. It is not legal advice.*
