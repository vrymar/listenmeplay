# Listen Me Play

Listen Me Play is an Android piano practice app for the Kawai ES120. It captures notes, hold times, MIDI velocity, and pedal use over Bluetooth MIDI. After a short pause it shows the phrase's metrics. With ChatGPT connected, it can suggest a tip and a follow-up exercise in English.

## First practice session

1. Build and install `build/ListenMePlay.apk` on a phone running Android 12 or later. Android may ask you to allow installation from the app used to open the APK.
2. Enable Bluetooth MIDI on your ES120. In Listen Me Play, tap **Connect MIDI**, grant access to nearby devices, and select **ES120**. If the piano does not appear, close PianoRemote or any other app currently connected to it. [Kawai ES120](https://www.kawai-global.com/product/es120/)
3. Start playing. Phrase metrics appear after about two seconds of silence. In **Free play**, **Rhythm evenness** measures the consistency of the intervals between notes and chords. For timing accuracy against a target, select an exercise from the practice mode menu. Numbers indicate beat positions, and a `+` joins notes played as a chord.
4. Use **Demo** to play a test phrase while the piano is disconnected. Recorded sessions appear in **Practice history**. MIDI capture runs while the app is open on screen.

## Coaching with your ChatGPT plan

1. Open **Settings → ChatGPT plan**, or tap **Continue with ChatGPT** in the piano connection section.
2. Sign in to an eligible ChatGPT account in your Android browser and grant permission to use your plan. After sign-in succeeds, tap **Open Listen Me Play**. If sign-in was interrupted, check its status under **Settings → ChatGPT plan**. **Retry sign-in** reuses the existing registration.
3. To check the connection, select **ChatGPT plan → Test a demo tip**. During practice, tips appear after ChatGPT finishes processing a phrase. Tap **Read more** to expand a longer tip.

This mode connects directly to OpenAI from the phone and requires no separate API key or relay. Requests count against the available allowance. Select **View ChatGPT usage** to check your limits. [Using your ChatGPT plan in other apps](https://help.openai.com/en/articles/20001542-using-your-chatgpt-plan-in-other-apps-and-sites)

## Coaching through your own server

This mode uses a billable OpenAI API key on your server and a separate connection code on your phone. [OpenAI API key safety](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety)

1. On Windows, enable USB debugging on your phone and connect it to your computer. Approve the Android debugging prompt. With JDK 17 or later and Android SDK Platform-Tools installed, run `./start-coach.ps1 -Usb` from the project directory.
2. Enter your OpenAI API key when prompted. The server displays the local address `http://127.0.0.1:8787` and the connection code. Leave the terminal open. The code is saved locally in `.relay-token` for future sessions.
3. In Listen Me Play, open **Settings**, turn off **Use your ChatGPT plan**, enter the address and code, and tap **Test server**. Enable **ChatGPT tips after each phrase** and save. If you enable **Read tips aloud in English**, make sure Android has an English text-to-speech voice installed.
4. Phrase metrics appear after a pause. The tip and follow-up exercise appear when OpenAI responds. Requests include phrase metrics, up to 24 played notes, and a short summary of the last three attempts.

For wireless use, set up Android Wireless Debugging with `adb reverse` or host your relay behind HTTPS. Run `java relay/CoachRelay.java` with `OPENAI_API_KEY` and `LISTENMEPLAY_TOKEN` set in the environment. The HTTPS proxy must forward `/health`, `/coach`, and the `Authorization` header to the local relay. Set `LISTENMEPLAY_PORT` to change the port or `LISTENMEPLAY_MODEL` to override the default `gpt-4.1-mini`.

## Build

On Windows, run `./build-android.ps1` to produce a signed debug APK at `build/ListenMePlay.apk`. The script uses Android SDK Platform 37.0, Build Tools 36.0.0, and JDK 17 or later. Pass `-Sdk` and `-Jdk` to override the default paths. You can also open the Gradle project in Android Studio.

## Tests

GitHub Actions runs the MIDI, practice, and ChatGPT plan tests on every pull request and push to `main`. Run the same tests locally with JDK 17 or later, Maven, and PowerShell 7.4 or later.

```powershell
pwsh -File ./tests/run-tests.ps1
```
