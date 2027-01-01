### Privacy policy ###

**Last updated:** January 1, 2027

This policy describes how **Simple Browser** (“the application”) handles information. The application is open-source software. Simple Browser is a fork of [TV Bro](https://github.com/truefedex/tv-bro), originally written by **Fedir Tsapana**, and is maintained by **SimpleSoftware**. The contributors of this fork are listed on its [GitHub contributors page](https://github.com/SimpleSoftwareLTDA/SimpleBrowser/graphs/contributors).

---

#### Information the application collects ####

The application sends **usage statistics**, described next. They are **on by default, and you can turn them off**: the application tells you about them the first time it opens, and sends nothing until you answer that notice. Apart from them, the application **does not transmit analytics or usage data** from your device to us or to third-party analytics services as part of the app’s own behavior.

#### Usage statistics ####

Unless you choose **Turn off** in the notice, or turn off **Settings → About → Share usage statistics** at any later time, the application tells us which of its features are used, so that we can improve it. The events are sent over HTTPS to **PostHog**, an analytics service, and stored in the **United States**. The `foss` build has no usage statistics.

**What is sent:**

- one of these events: the browser was opened (at most once a day), a video started in the built-in player, a download started, a voice search was made;
- the version and build of the application, the interface in use (TV or phone) and the Android API level;
- a **random identifier** created when you accept the notice or turn the setting on, which tells installations apart. It is not linked to your name, accounts or device identifiers.

As with any internet connection, PostHog receives the **IP address** the request comes from. We ask PostHog not to look up a location from it.

**What is never sent:** addresses or titles of pages, searches, anything you type or say, history, bookmarks, names or addresses of downloads and videos, and the model of your device. **Nothing is sent in incognito mode.**

**Turning it off** stops the sending and deletes the identifier from the device, which then only remembers that the statistics are off; turning it on again creates a new one. The identifier is not included in backups. Because the events carry nothing else that identifies you, we cannot find the ones already sent once the identifier is deleted.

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
