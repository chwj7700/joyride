# <img src="docs/icon.svg" width="40" height="40" align="absmiddle" alt=""> Joyride

An experimental port of OpenAI's Skydive to Android. **[Install Here](https://github.com/fundotinc/joyride/releases/latest)**

Joyride requires access to OpenAI’s Skydive, which is currently available to **ChatGPT Pro** users in supported regions outside the EU, Switzerland and the UK. See the [OpenAI announcement](https://openai.com/index/meet-skydive/) for full eligibility criteria.

The same APK works on 32-bit and 64-bit ARM phones running **Android 13 or later**.

[![Discord](https://img.shields.io/discord/1544483755685585028?label=Discord&logo=discord&logoColor=white&color=5865F2)](https://discord.gg/qYBbGmwBhr)

https://github.com/user-attachments/assets/b813320c-8d24-4f45-96f4-c1636f3f0c61

[Install the latest APK](https://github.com/fundotinc/joyride/releases/latest)

## How to use

1. Unpack the Joyride package.
2. Sign in with ChatGPT.
3. Tap **Enable app access**, then turn on [**Joyride Controls**](docs/controls.jpg) in Android’s Accessibility settings.
4. Tap **Start** for voice, or **Type a command** for text. Enter a command, tap **Continue**, and approve screen sharing. A text session uses screen control without microphone access.

To open the text prompt from both the widget and Quick Settings, turn on **••• → Use text for widget and tile**. Leave it off for one-tap voice sessions. The shortcuts return you to the previous app after you approve sharing.

During a voice or text session, expand the Joyride notification and tap **Add a request**. Type directly in the notification and tap the send arrow. Close the notification shade to return to your work. Joyride stays in the background. Allow notifications to use this shortcut. The separate stop action ends sharing.

Tap a response bubble to reply over the current app. Messages appear in order for 15 seconds each. Tap **Next** to move on sooner. The timer and automated input pause while you type. Sending or cancelling advances to the next message. Text annotations use the same tappable bubbles. The home screen widget and **Add a request** in Joyride also send follow-ups in the same session.

On Samsung Galaxy, go to **Accessibility → Installed apps → Joyride Controls** and turn on the top switch.

To launch from Quick Settings, open the **•••** menu, choose **Add to Quick Settings**, and confirm. Tap the Joyride tile to start a session. Joy starts on the app you were using instead of the home screen. When it shows **Active**, tap it again to stop sharing.

To add a home screen widget, open the **•••** menu and choose [**Add Widget to Home**](docs/widget.png). Tap Joy to start a session or send a follow-up while sharing.

During a session, Joyride keeps your screen awake and shares your screen with OpenAI along with your typed command or microphone audio. Tap **Stop** in Joyride to end sharing.

Choose **••• → Session limit** before starting to set the limit to 10, 30, or 60 minutes. The default is 60 minutes.

Choose **••• → Mute microphone** in Joyride while connecting or during a call. Screen sharing and remote control continue. Choose **Unmute microphone** in the same menu to speak again.

In the text dialog, select **Repeat until session ends** to repeat that request after each completed turn. Joyride waits at least five seconds after a turn stop and waits for outstanding receipts and safety checks. There is no timer-based retry if the server never signals a turn stop. Use this for repeatable work only. Payment, deletion and message sending could happen multiple times.

Tap **Stop repeating** in the notification or tap the repeat status in Joyride to cancel future repeats. Sending a new text request replaces the previous one. Use **Stop** or turn off the screen to end sharing immediately. Session time limits, hangups and connection failures still end the session.

## Session context

Select **Include excerpts of earlier requests in follow-ups** to keep the first and three recent distinct accepted text requests in memory for this session. Joyride extracts up to 320 UTF-16 units per request. With only this option enabled, summaries exclude agent replies and action details.

During a session open **••• → Session context** to review excerpts and command counts, set a pinned note (up to 512 units), change the options, or clear the local context. The reference budget is 1,536 units for session-only memory or 6,144 with saved progress, within the 8,192-unit message limit. New input wins if there is no room. Clearing memory affects future messages only. The server model and context window stay the same.

### Resume a task

1. Enable **Save task progress and replies for later** in the text dialog or **••• → Session context**. This also enables request excerpts. The first saved content replaces the one previous record. Ordinary sessions leave the record alone.
2. After disconnection, open **Resume saved task** on the home screen. Review the timestamp, requests, note, recent actions, outcomes and agent reports. Add a correction or next step (up to 1,024 units) if needed.
3. Tap **Resume** and approve screen sharing again. Joyride opens a fresh text session using the reviewed record. Repeat mode stays off. The agent is asked to check the current screen, avoid repeating finished work and confirm uncertain external actions before retrying. Check the outcome yourself before continuing a sensitive task.

Adjacent identical actions are counted together. The record retains eight recent groups plus the latest failure, skip, uncertain dispatch and up to three recent agent reports (384 units each). Device success only means dispatch was accepted. Agent reports are unverified excerpts. A missing result is marked unknown. Voice recordings, screenshots, clipboard data, raw editor contents and key arguments are excluded. Requests, pinned notes, package names and agent replies can still contain private information. They are sent as context on follow-ups and confirmed resume.

The phone writes one encrypted checkpoint after updates, using Android Keystore and app-private storage excluded from backups. Abrupt process death may lose the latest pending write. Use **Delete record** in the preview, clear a saved task during the session, or sign out to erase the local copy. Fresh sign-ins also clear it. Token refreshes preserve it.

In the text dialog, **Shorten** prepares a draft from 128–65,536 UTF-16 units without sending it. It keeps the beginning, end and selected constraint lines. Review omissions before sending or tap **Restore** to recover the draft. Notification and bubble replies are never shortened automatically.

## Develop

Use JDK 21, Android SDK 37, Build Tools 37.0.0 or 36.0.0, and Node 24+. Set `JAVA_HOME` and `ANDROID_HOME`.

For a debug build, run `./gradlew assembleDebug` and install `app/build/outputs/apk/debug/app-debug.apk`.
Look for **Joyride Dev** and **Joyride Controls (Dev)** when testing alongside the release app.

```sh
./gradlew testDebugUnitTest lintRelease
node --test tests/*.test.mjs
./gradlew connectedDebugAndroidTest  # Set ANDROID_SERIAL first
```

The [device benchmark](docs/benchmark.md) runs locally without a ChatGPT account.

## Release

Bump `versionCode` and `versionName` in `app/build.gradle.kts`. Point `SKYDROID_KEY_DIR` (default `~/.local/share/skydroid`) at the original `release.p12` (alias `skydroid`) and its one-line `password` file.

Run `./scripts/release.sh` to test, sign, and verify. Attach `joyride.apk` and `joyride.apk.sha256` from `app/build/outputs/apk/release/` to a private GitHub Release.

---

[MIT License](LICENSE). Made by [fun.inc](https://fun.inc/). Not affiliated with OpenAI.
