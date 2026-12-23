# Switchboard

An Android home screen and assistant that works with any AI model. Plug in the one you like, or several, and switch between them from the home screen.

![Home screen, a chat with an approval card, and the model list](docs/screens.png)

**Status: early.** The interface has been tested in a browser. The Android build is new and needs testing on real phones.

## What it does

- Replaces your home screen, and can take the assistant slot that Google normally has
- Works with models on a home server, on the phone or online
- Sends the same question to a second model so you can compare answers
- Offers phone actions (texts, alarms, timers, maps, opening apps) and runs one only after you tap **Do it**
- Keeps files where you choose: your own Google Drive, or a drive on your own computer
- Has nine fonts, including Old English, and lets you add your own font files
- Gives your AI a look: a glowing orb, a star system, a digital swirl, an animal, an anime character or a figure from history. You can choose it, the AI can, or both
- Has its own digital world: jack in to see your AI full size in armor, tap the floor to walk it around, and watch it power up while it thinks
- Plays with you: bugs sneak into its world, you spot them and it fixes them. Rounds are timed, and you pick how long
- Follows a real agent: if your model is a Habitat agent, its character walks, tires, charges and sleeps along with it (read-only)
- Wakes you up: your character brings a giant alarm clock and rings until you press a button
- Lets you pick a background color, or a slideshow of your own pictures that changes as often as you like
- Lets you hold the home button in any app and ask your AI about what’s on the screen
- Reads answers out loud
- Tells you what’s coming up around town, with alerts the evening before, from news topics you choose and event calendars you add, and lets your AI suggest things to do
- Has a chair for your AI, so you can scroll together, with a timer if you want one
- Puts your app and the assistant side by side on an unfolded or wide screen

## Models it can use

| Where | How |
|---|---|
| Home server | Ollama, LM Studio or llama.cpp |
| On the phone | Any OpenAI-style server running on it |
| Online | Claude, OpenAI, Gemini or OpenRouter, with your own API key |
| Anything else | Any service that accepts OpenAI-style requests |

For Ollama on another computer, start it with `OLLAMA_HOST=0.0.0.0` so the phone can reach it. Do this only on a network you trust.

## Where files go

Nobody hosts files for you, including this project. Pick one under **All apps > Your files**.

- **Google Drive** uses the Drive app and account already on the phone. Switchboard never sees the Google password.
- **Home drive** is a folder on your own computer. Copy `home-drive/home_drive.py` to that computer, install Python 3.9 or newer, and run `python home_drive.py`. Type the address and access code it shows into the app.

The home drive can list, download and add files. It can't delete or replace them. It isn't encrypted, so use it only on Wi-Fi you trust and never open its port to the internet. To reach it away from home, use a private VPN such as Tailscale. It isn't a backup, so keep a second copy of anything important.

## Install

Needs Android 10 or newer.


1. Open the **Actions** tab, pick the latest green build and download **switchboard-apk**.
2. Unzip it and open `app-debug.apk` on your phone. Android will ask you to allow the install.
3. Press the home button and choose **Switchboard**.
4. For the assistant, go to **Settings > Apps > Default apps > Digital assistant app** and choose **Switchboard**.

To go back, choose your old home app in **Settings > Apps > Default apps > Home app**.

From version 0.2.2, new versions install over the old one and keep your saved models and keys. If you have an older version, uninstall it first. That erases what it saved.

## Privacy

- Your questions go only to the models you choose. There are no accounts, ads or tracking.
- API keys are encrypted with the phone's keystore. They are never sent over plain http outside your own network.
- Chats are kept on the phone.
- Your screen is captured only when you hold the home button. The picture and words stay in memory, and go to your chosen model only when you ask a question. Password boxes are left out of the words, but anything visible can be in the picture. Android blocks pictures of apps that forbid them, such as many banking apps.
- Speech uses whichever speech service your phone has, which may be an online one.

## Work on it

The interface is one file, `app/src/main/assets/index.html`. Open it in a browser and it runs with sample answers. The native side is in `app/src/main/java`: `MainActivity.java` for the launcher, and three small files for the wake-up call.

To build it yourself, open the folder in Android Studio, or run `gradle assembleDebug` with Gradle 8.9, JDK 17 and the Android SDK.

## Not done yet

- Showing answers as they're written
- The character sitting with you while you use other apps
- Suggestions from your calendar
- Home screen widgets and folders
- A signed release

## License

MIT for the code. The fonts are free to share under their own licenses, in `docs/fonts`.

Switchboard is independent. It isn't made or endorsed by Anthropic, Google, OpenAI or any other model provider.
