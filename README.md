# Hold to Talk

A mic bubble for Android that sits next to your keyboard. Hold it, talk, let go, and clean text lands in the box you're typing in. It works alongside Gboard or any other keyboard and never presses Send.

- **Hold** the bubble to talk and let go to finish. **Tap** it to lock the mic on, and tap again to stop.
- **Drag** it to move it. It shows only while the keyboard is open, and never on password fields.
- Cleanup removes filler words, applies spoken corrections, and spells the names on your word list correctly.
- Speech goes to Google Gemini with your own key, or stays on the phone with a downloaded model.
- New versions install themselves from this repository's [releases](../../releases).

## Install

1. On your phone, open the [latest release](../../releases/latest) and download `hold-to-talk.apk`.
2. Open it and allow the install.
3. In the app, allow the microphone, turn on the accessibility service, and add your Gemini API key.
4. Tap the version row under **App updates** to let the app update itself.

If Android greys out the accessibility switch, open the app's page in Android settings, tap the three dots, and choose **Allow restricted settings**.

## Build

`./gradlew assembleDebug` needs JDK 17 and the Android SDK. GitHub runs the tests on every push. `scripts/release.sh` builds and signs a release, using a signing key that is kept outside this repository.

## Credits

Based on [Phone Whisper](https://github.com/kafkasl/phone-whisper) by kafkasl (Apache 2.0, see [LICENSE](LICENSE)), modified for hold-to-talk, word lists, offline cleanup and self-updates. The offline cleanup rules in `com/voicerewriter/textproc` are from [OpenWispr](https://github.com/RohitAg13/openWispr) (MIT, see [licenses](licenses/OpenWispr-MIT.txt)). On-phone speech uses [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx).
