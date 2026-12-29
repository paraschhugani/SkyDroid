<h1 align="center">SkyDroid</h1>
<p align="center">
  <strong>Open-source Android Skydive</strong><br>
  You do the talking. skydroid does the tapping.
</p>

<p align="center">
  <img src="docs/images/home.png" width="39%" alt="SkyDroid welcome screen with the Login with ChatGPT button">
  &nbsp;&nbsp;
  <img src="docs/images/control.png" width="39%" alt="Preview of the SkyDroid pointer over the Clock app with a floating blue stop button">
</p>
<p align="center"><sub>Android emulator · Welcome screen and a preview of phone control over Clock</sub></p>

SkyDroid is an independent voice assistant for Android. Ask it to open an app, scroll a page, or fill in a text field. A pointer shows where it will tap. Drag the blue waveform out of the way, or tap it to end the session.

> **Developer preview**<br>
> This repository includes ChatGPT sign-in, Android controls, and an experimental WebRTC client. The private session engine used in the original phone test is excluded. OpenAI documents [ChatGPT plan access](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference) for the Responses API. A successful login does not establish [GPT-Live](https://developers.openai.com/api/docs/guides/live) access. An authenticated live call with this public client remains unverified.

## Start a session

1. Tap **Login with ChatGPT**. Review the OpenAI request in your browser and return to SkyDroid.
2. Tap **Start SkyDroid**. Enable **SkyDroid Controls** in Android Accessibility settings if you want the app to interact with other apps.
3. Allow microphone access and choose what to share in Android’s screen picker. Start with a non-sensitive screen.
4. When the waveform says **Listening**, describe what you want to do. Review proposed actions and choose **Allow** or **Decline**.
5. Tap the waveform or use **Stop session** in the Android notification to end sharing.

On supported phones, open **Settings → Power button shortcut** to choose SkyDroid as your digital assistant. Hold the power button while the phone is unlocked to request a session. Android still asks for screen sharing permission.

## Build on Android

Use JDK 17, the Android SDK with platform 37, and an Android 11 or newer device. Set `ANDROID_HOME` to the SDK location or open the project in Android Studio.

```sh
git clone https://github.com/paraschhugani/SkyDroid.git
cd SkyDroid
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Run the local checks with `./gradlew :app:testDebugUnitTest :app:lintDebug`. They cover sign-in validation, assistant activation, overlay placement, and action handling. They do not require an account.

## Privacy and control

- Sign-in runs in the browser. SkyDroid encrypts saved credentials with a key held in Android Keystore.
- During live sessions, OpenAI receives microphone audio, shared screen video, and visible interface information. Keep private messages, payment screens, passwords, and verification codes out of view.
- The app uses Accessibility to read controls and perform approved actions. It checks the current screen before using a previously identified target. You can revoke access in Android settings.

## Source guide

| Area | Entry point |
| --- | --- |
| Browser sign-in and return | [BrowserLogin.java](app/src/main/java/dev/skydroid/BrowserLogin.java) |
| Screen sharing and session lifetime | [ShareService.kt](app/src/main/java/dev/skydroid/ShareService.kt) |
| Audio, video, and WebRTC | [LiveCall.kt](app/src/main/java/dev/skydroid/LiveCall.kt) |
| Action requests and results | [LiveDelegation.kt](app/src/main/java/dev/skydroid/LiveDelegation.kt) |
| Android controls and approval prompts | [Controls.kt](app/src/main/java/dev/skydroid/Controls.kt) |

## License

SkyDroid’s original source is available under the [MIT License](LICENSE). The Gradle wrapper and third-party dependencies retain their own licenses. SkyDroid is independent of OpenAI.
