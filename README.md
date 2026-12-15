# Poushe

**Poushe** is an Android media streaming application designed to help users discover and watch movies and TV series available from supported network media servers. It brings locally available media into a clean, modern browsing experience, with a focus on BDIX-friendly streaming.

## Features

- **Movie and TV browsing** — explore movies and TV-series collections from supported media sources.
- **Automatic catalog sync** — scan supported servers and keep the local media catalog up to date.
- **Movie details** — view available metadata such as synopsis, release year, genres, runtime, rating, director, cast and age certification, enriched through [The Movie Database (TMDB)](https://www.themoviedb.org/).
- **Search and discovery** — find titles in the available catalog.
- **Watchlist** — keep track of titles you want to watch.
- **Video playback** — play supported media streams inside the Android app.
- **Modern Android interface** — a dark, media-focused UI built with Jetpack Compose.

> **Note:** Available titles, metadata and playback depend on the supported media servers, network/ISP access and the availability of matching TMDB information. Not every title will necessarily have complete metadata.

## Technology

- **Language:** Kotlin
- **UI:** Jetpack Compose / Material 3
- **Networking:** Retrofit and OkHttp
- **HTML parsing:** Jsoup
- **Media playback:** AndroidX Media3 / ExoPlayer
- **Metadata:** TMDB API
- **Local data:** Room

## Requirements

- Android device running **Android 7.0 (API 24) or later**.
- Internet or access to a supported local/BDIX network for catalog syncing and streaming.
- A TMDB API key configured locally if you are building the app and want TMDB metadata lookup.

## Build from source

1. Clone the repository:

   ```bash
   git clone https://github.com/ParthaDummy03/Poushe.git
   cd Poushe
   ```

2. Check out the development branch:

   ```bash
   git checkout Poushe
   ```

3. Configure your local Android SDK and TMDB API key. Add this line to the root `local.properties` file (the same file that contains `sdk.dir`):

   ```properties
   TMDB_API_KEY=your_tmdb_v3_api_key
   ```

   For GitHub Actions APK builds, add a repository Actions secret named `TMDB_API_KEY` under **Settings → Secrets and variables → Actions**. The key is never committed to the repository. Without it, the app still builds, but TMDB metadata requests are disabled.

4. Build the debug APK:

   **Windows (PowerShell):**
   ```powershell
   .\\gradlew.bat assembleDebug
   ```

   **macOS / Linux:**
   ```bash
   ./gradlew assembleDebug
   ```

5. Find the generated APK under:

   ```
   app/build/outputs/apk/debug/
   ```

## Project status

Poushe is under active development. Features, supported media sources and the interface may change as the project evolves.

## Credits

- Movie and TV metadata is provided by [The Movie Database (TMDB)](https://www.themoviedb.org/). Poushe is not endorsed or certified by TMDB.
- This project is intended as a media browsing and playback client. Users are responsible for ensuring they have the right to access and stream content from their chosen media sources.
