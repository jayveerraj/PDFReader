# PDF Reader

A simple PDF viewer for Android. It only shows PDFs; it doesn't edit them.

## Features

- Opens PDFs from the phone with the **Open PDF** button, or from other apps with **Open with** or **Share**
- Pages scroll from top to bottom
- Pinch to zoom (up to 5×), double-tap to zoom in or back out
- Tap the page to hide the bars and read full screen
- Go to page: tap the page number at the bottom, or use the menu
- Light, Paper, Sepia and Dark themes, remembered between sessions. Paper is a warm off-white, low-glare page; Dark turns white pages black with light text
- Search the text of the PDF, with every match highlighted and buttons for the previous and next match (Android 15, or Android 12 to 14 with a recent Google Play system update)
- Password-protected PDFs ask for their password (same Android versions as search). The password is never stored
- Recent files, each reopening at the page you left it on

## Privacy

No ads, no analytics, no tracking and no logging.

- The app has **no internet permission**, so it can't send anything anywhere. The build removes that permission even if a library asks for it.
- PDFs are drawn by Android's built-in PDF renderer. No third-party PDF library is used.
- The app only reads the files you open. It doesn't ask for storage permission.
- The recent files list and last pages are stored only in the app's own storage. Remove a file with ✕, or use **Clear recent files**. Removing a file also gives up the app's access to it.
- Android backup and device-to-device transfer are turned off.
- If another app shares a PDF in a way that can't be read directly, the app makes a temporary private copy, deleted when the PDF is closed.
- Only `content://` links are accepted from other apps, never direct file paths.

## Limitations

- On Android 11 and older, and on Android 12 to 14 without a recent Google Play system update, text can't be searched and password-protected PDFs can't be opened.
- Text can't be selected or copied.
- Files opened with **Open with** or **Share** only appear under Recent when the sending app allows lasting access. Files picked with **Open PDF** always do.

## Download / build

The app is built by GitHub Actions ([`.github/workflows/android.yml`](.github/workflows/android.yml)) on every push to `main`, or manually from the **Actions** tab (**Android Build** → **Run workflow**).
Only a signed release build is made: minified, without logging, and not debuggable. No debug or unsigned APK is ever built; the build fails if the key is missing.
It is signed with the PDF Reader release key, stored only as GitHub Actions secrets (`PDFREADER_KEYSTORE_BASE64`, `PDFREADER_KEYSTORE_PASSWORD`, `PDFREADER_KEY_ALIAS`), so every new build installs as an update and keeps your recent files.
Download the `PDFReader-release` artifact from the workflow run, unzip it and install `app-release.apk` on the phone.

## License

GPL-3.0, see [LICENSE](LICENSE).
