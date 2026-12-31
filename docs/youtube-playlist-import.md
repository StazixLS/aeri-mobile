# Import a YouTube playlist from an Android account

This experiment uses the [Android authorization API](https://developer.android.com/identity/authorization) to read playlists owned by a Google account already on the phone. The account may differ from the one signed into YouTube Music. Importing leaves Music sign-in, library sync, history and playback unchanged.

## Set up a test build

1. Enable **YouTube Data API v3** in a Google Cloud project. Configure the OAuth consent screen for testing, include the test account and request only `https://www.googleapis.com/auth/youtube.readonly`. Google grants read access to YouTube beyond the single playlist the listener picks.
2. Run `./gradlew :app:signingReport`. Create an Android OAuth client for package `app.aerimusic.android` and the SHA-1 fingerprint of the certificate signing the installed APK. Register a separate client for a different signing key. Keep signing keys private. This flow needs no client secret in the app.
3. Build and test with the option enabled.

```sh
./gradlew -PyoutubeImport=true :app:testDebugUnitTest --tests '*YouTubePlaylistsTest' :app:assembleDebug
```

Without the property, Gradle leaves out the import code, resources and Play services auth dependency. On builds with the option, the row is hidden if Google Play services is unavailable.

## Try it

| Default build | Import enabled | Android picker on a phone without accounts |
| --- | --- | --- |
| ![Spotify and files](youtube-playlist-import/default.png) | ![YouTube import above Spotify](youtube-playlist-import/enabled.png) | ![Android offers to add an account](youtube-playlist-import/picker.png) |

1. Open **Import playlists** while signed out of Music. Tap **Import a YouTube playlist**. Cancel the Android account picker and check that nothing was saved.
2. Choose a test account. Decline consent, then try again and allow access. Google may ask for verification or reuse a previous grant.
3. Pick a playlist you own with more than 50 videos. Check the counts and cancel. Repeat and tap **Save on phone**. Check order, duplicates and the local copy after restarting. The copy contains video references and metadata. No audio is downloaded.
4. Repeat with another account. Check that the selected account determines the list and the Music session stays unchanged. Remove the app’s grant in [Google Account connections](https://myaccount.google.com/connections) and check the next authorization.

## Limits

The app reads [playlists.list](https://developers.google.com/youtube/v3/docs/playlists/list) with `mine=true`, then [playlistItems.list](https://developers.google.com/youtube/v3/docs/playlistItems/list) for one playlist. Each page uses API quota. Each list is limited to 100 pages and 5,000 entries. Failed or incomplete reads produce no local copy. Duplicates and entries missing a valid video ID, title or owner are skipped. A video can still be unavailable for playback.

Before distribution, review OAuth verification, API quota, and [YouTube API policies](https://developers.google.com/youtube/terms/developer-policies) on storing, refreshing and deleting data, including after revocation. This prototype makes a one-time local copy and has no background refresh or automatic deletion.
