# CCU Deck

An Android app to control a Homematic CCU3 in your home network. It talks directly to the CCU: no cloud, no account, no add-on on the CCU.

*Eine Android-App zur Steuerung einer Homematic CCU3 im Heimnetz, ohne Cloud, Konto oder Zusatzsoftware. Die App gibt es auf Deutsch und Englisch; Fragen und Fehlermeldungen sind auch auf Deutsch willkommen.*

## Features

- **Categories** (Gewerke) with the current state of all devices: lights, sockets, dimmers, blinds, thermostats, contacts, sensors, meters. Homematic and Homematic IP.
- Switch, dim, move blinds and set temperatures directly from the list
- **System variables**: view and change
- **Programs**: view and start
- **Diagrams** recorded by the CCU, from one day to five years
- **Notifications**: alarm and service messages, with a counter
- Put every list in your own order
- A demo with invented devices, to try the app without a CCU
- Easy on the CCU: one request at a time, and only while the app is visible

## Requirements

- Android 8.0 or later
- A CCU3. The app was developed and tested with one; other systems with the same interface may work, but are untested.
- The CCU must allow access to its script interface from your phone. On the CCU, open *Settings → Control panel → Configure firewall* and allow access to the *Remote Homematic-Script API* (German: *Einstellungen → Systemsteuerung → Firewall konfigurieren*).
- Your phone has to be in your home network, or connected to it by VPN. **Never make the ports of your CCU accessible from the internet.**

If authentication is switched on in the CCU (recommended), enter the user name exactly as it is written there, including upper and lower case. With a login, the connection is always encrypted.

## Which version?

| From | App ID |
|---|---|
| F-Droid, GitHub | `io.github.twodeckhands.ccudeck` |
| Google Play | `io.github.twodeckhands.ccudeck.play` |

Both are the same app. They have different IDs so that one store never tries to replace the version from the other. They do not share their settings.

## Building

You need a JDK (17 or later) and the Android SDK.

```
./gradlew :app:testFdroidDebugUnitTest :app:assembleFdroidDebug
```

## Privacy

The app sends nothing to us or anyone else. See the [privacy policy](PRIVACY.md).

## Contact and licence

Two Deckhands are a human and an AI (Claude), who wrote this app together. Please report problems as an [issue](https://github.com/twodeckhands/ccudeck/issues) or by email to twodeckhands@mailbox.org. Remove serial numbers and other private details from screenshots and logs first.

CCU Deck is free software under the [GNU General Public License, version 3](LICENSE) (GPL-3.0-only). It comes without any warranty. Do not use it for anything safety-critical, and do not rely on it as a fire or burglar alarm.

It uses AndroidX, Kotlin, OkHttp and Material Symbols, all under the Apache License 2.0.

Homematic is a brand of eQ-3 AG. This project is not affiliated with or endorsed by eQ-3 AG.
