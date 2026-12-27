# Hold to Talk

A mic bubble for Android that sits next to your keyboard. Hold it, talk, let go, and clean text lands in the box you're typing in. It works alongside Gboard or any other keyboard and never presses Send.

- **Hold** the bubble to talk and let go to finish. **Tap** it to lock the mic on, and tap again to stop. Settings can limit it to one or the other.
- Your words appear in the message box as you talk, then the cleaned-up text replaces them.
- A soft start sound, with three to pick from, stays silent whenever your phone is muted.
- With a keyboard up, the bubble sits on the keyboard's toolbar. With none, it hides. A Quick Settings button starts dictation anywhere else, and copies your words if there's no text box.
- **Not working?** in settings tests each part and copies a report without your key or your words.
- **Drag** it to move it. It never shows on password fields.
- Cleanup removes filler words, applies spoken corrections, and spells the names on your word list correctly.
- Works without any key: a free speech model on the phone writes your words, live and offline. With your own free Google Gemini key, Google does.
- New versions install themselves in the background and keep your settings and everything the app learned.

## Install

On your Android phone, [download the app](https://raw.githubusercontent.com/NMcG46/android-voice-keyboard/updates/hold-to-talk.apk), open the file, and tap **Install**. The app then walks you through setup, with a button for each step.

After that, new versions install by themselves.

## Build

`./gradlew assembleDebug` needs JDK 17 and the Android SDK. GitHub runs the tests on every push. `scripts/release.sh` builds a signed version, and `scripts/publish-update.sh` offers it to installed apps through the `updates` branch. The signing key is kept outside this repository.

## Credits

The app as a whole is under the [GNU GPL v3](LICENSE), because its keyboard is.

- Keyboard (`keyboard/`): [LeanType](https://github.com/LeanBitLab/LeanType) 4.4.6 (GPL v3), a version of [HeliBoard](https://github.com/Helium314/HeliBoard) and the Android Open Source Project keyboard ([Apache 2.0](licenses/AOSP-Apache-2.0.txt)). Changed to dictate with Hold to Talk, and to leave out plugins, online AI, camera access and its own updates.
- Swipe typing (`swipe/`): the engine and model of [LeanType-Swipe-Plugin](https://github.com/LeanBitLab/LeanType-Swipe-Plugin) ([MIT](swipe/LICENSE)).
- Bubble and dictation (`app/`, `voice/`): based on [Phone Whisper](https://github.com/kafkasl/phone-whisper) by kafkasl ([Apache 2.0](licenses/PhoneWhisper-Apache-2.0.txt)), modified for hold-to-talk, word lists, offline cleanup and self-updates.
- Offline cleanup rules (`com/voicerewriter/textproc`): [OpenWispr](https://github.com/RohitAg13/openWispr) ([MIT](licenses/OpenWispr-MIT.txt)).
- English words and next words (`tools/words`): made from [SODA](https://huggingface.co/datasets/allenai/soda) by the Allen Institute for AI and [Taskmaster](https://github.com/google-research-datasets/Taskmaster) by Google ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)), [Tatoeba](https://tatoeba.org) ([CC BY 2.0](https://creativecommons.org/licenses/by/2.0/)), [wordfreq](https://github.com/rspeer/wordfreq) by Robyn Speer ([CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)) and the Android Open Source Project word list (Apache 2.0). Counted, combined and filtered.
- On-phone speech: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx).
