# Prism SMS

**A thoughtful Android SMS app with a categorized inbox, quick message actions, and a calm, adaptive interface.**

![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
![Java](https://img.shields.io/badge/Java-Android-orange)
[![MIT License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Prism keeps everyday texting straightforward while making one-time codes, important conversations, and message cleanup easier to manage. Messages stay on your device unless you choose to export a backup.

## Features

### Messaging

- Send and receive SMS, including multi-part messages.
- Choose a SIM for a conversation or use Android’s default SIM on dual-SIM phones.
- Reply from expanded notifications and open a conversation directly from a notification.
- Copy an OTP, mark a message as read, or set a reminder from its notification.
- Save drafts as you switch between conversations.
- Schedule a message for later, then review, reschedule, send, or cancel it.
- Find matching contacts as you type a recipient.
- Select and copy any part of a message. Tap a detected verification code to copy it in one touch.
- Search messages with time-period and direction filters.

> Prism sends SMS through Android’s telephony service. It does not provide RCS.

### Inbox and organization

- Filter conversations into **All, OTPs, Banking, Transactions, Promotions, Important, Personal, Orders & Travel, Alerts & Reminders,** and **General**.
- Automatically classify messages on device using message text and sender patterns. Correct a category for one message or teach Prism how similar messages from that sender should be categorized.
- See unread counts for the inbox, each category, and individual conversations. Mark a category or the whole inbox as read.
- Swipe between inbox categories and configure message swipe actions.
- Pin or mute conversations, archive conversations or individual messages, and block senders.
- Select conversations for bulk deletion. In a chat, select messages to copy, forward, or delete; restore binned messages when needed.
- Move messages to the Bin before permanent deletion. Choose a retention period, restore items, delete selected items permanently, or empty the Bin.
- Optionally move older OTP messages to the Bin automatically, with safeguards for starred, archived, corrected, and restored OTPs.

### Privacy and backup

- Create and restore SMS backups in JSON or password-protected `.prism` format.
- Encrypted backups require their password to restore on another device. Prism cannot recover a forgotten backup password.
- Choose whether notification previews show message content, and use notification actions to mark messages read or copy detected OTPs.
- Review third-party and system apps whose SMS permissions Android makes visible to Prism.
- Prism does not upload messages for categorization. Backup files are saved only to a location you choose.

### Personalization

- Use White, Dark, or Auto appearance, with Adaptive, Dusk, Eucalyptus, Clay, or AMOLED palettes where available.
- Add reminders to messages and return to the original message when it is time to follow up.
- Manage blocked numbers, archived conversations, scheduled messages, reminders, and backup settings from Settings.

## Requirements

- Android 10 (API 29) or later.
- A phone with telephony hardware for sending and receiving SMS.
- Prism must be selected as the default SMS app for full inbox and messaging features. Android controls this role and its permissions.

## Build from source

Install JDK 17 and Android SDK Platform 35, then build a debug APK from the project root:

**Windows PowerShell**

```powershell
.\gradlew.bat assembleDebug
```

**macOS or Linux**

```sh
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Android Studio can also open this project directly.

## Permissions

Android grants the SMS permissions required for the default SMS role. Prism also requests contacts access to show contact names and match recipients while composing, phone access for SIM selection, and notification permission for message notifications and their actions. You can deny optional permissions, though related features may be limited.

## License

Prism SMS is licensed under the [MIT License](LICENSE). Third-party tools and libraries used to build the app remain subject to their own licenses.
