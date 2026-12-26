# Post Drive

**Post Drive** is a file manager for Android with your **Mailflare Drive** built in: browse, open, upload, download,
move, rename and share the same files and folders as in [Mailflare](https://github.com/supchris86/mailflare) on the
web. It's the Drive sibling of [Post Calendar](https://github.com/supchris86/post-calendar) and
[Post Contacts](https://github.com/supchris86/post-contacts), in Post's Material 3 Expressive look.

Post Drive is built on **[Material Files](https://github.com/zhanghai/MaterialFiles)** by Hai Zhang and contributors,
and, like it, is free software under the **GNU General Public License v3.0** (see [LICENSE](LICENSE)). Everything
Material Files does is here too: phone storage, archives, root, FTP, SFTP, SMB and WebDAV, a text editor, an image
viewer and more. See [README-MaterialFiles.md](README-MaterialFiles.md) for Material Files' own description.

## What Post Drive adds

- **Mailflare Drive** as a storage of its own (`mailflare://`), first in the side menu. Sign in with your Mailflare
  email and password (and an authenticator code if your account asks for one). Mailflare keeps the sign-in for 30
  days; then Post Drive asks again. Your password isn't stored.
- **Stays signed in**: the sign-in is kept on its own as well as in the side menu, so closing the app (or the system
  clearing it) never signs you out. Mailflare ends a sign-in after 30 days; then Post Drive asks again.
- **Widgets**: *Recent files* (your newest files and folders, tap to open), *Quick actions* (Drive in the middle with
  Search, Upload, Camera and New folder around it), a *shortcut bar* and a *shortcuts* grid. Upload and Camera put
  files straight into the top of My Drive. On Android 12 and later they follow your wallpaper's colors.
- Files stream from Drive in ranges, so images, video and archives open without downloading everything first.
  Uploads go up in parts, as Mailflare's web app does, and an interrupted one picks up where it stopped.
- Deleting moves files to **Mailflare Drive's trash**, where they can be restored for 30 days.
- **Material 3 Expressive** in Post's orange, on by default.
- Material Files' Firebase crash reporting is removed: Post Drive sends nothing anywhere except to the servers you
  connect it to.

## Building

```
./gradlew :app:assembleDebug
```

Release signing reads `signing.properties` (see `signing.properties.example`) or the `STORE_FILE`, `STORE_PASSWORD`,
`KEY_ALIAS` and `KEY_PASSWORD` environment variables; without them the release build is unsigned. CI
(`.github/workflows/android.yml`) builds the debug APK, the release APK and the Play bundle.

## PDF viewer

PDFs open in the built-in viewer, [GrapheneOS PdfViewer](https://github.com/GrapheneOS/PdfViewer) (MIT; pdf.js, Apache-2.0), in the `pdfviewer` module: the document is drawn by pdf.js in a locked-down WebView (no network, no PDF JavaScript). Long-press a PDF and choose Open with to use another app.
