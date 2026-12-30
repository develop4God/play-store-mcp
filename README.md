# Play Store MCP Server

> **Credit:** this server is a fork of [devexpert-io/play-store-mcp](https://github.com/devexpert-io/play-store-mcp) by the [DevExpert](https://github.com/devexpert-io) team (MIT, © 2025 DevExpert). Thank you for open-sourcing the original: it gave us a working MCP + Google Play foundation to build on. We took it at commit `b36fad39b4b636fb1948dc86372e03458661b3d6` after a manual source audit, and the original `LICENSE` is kept unchanged. Everything we changed is listed in [CHANGES.md](CHANGES.md).
>
> This fork is maintained independently by [develop4God](https://github.com/develop4God) and is not affiliated with or endorsed by DevExpert.

An MCP (Model Context Protocol) server that enables interaction with Google Play Console to deploy and manage Android applications.

## Safety model

- **Store listing changes are held back from Google review by default** (`changesNotSentForReview=true`). Some apps are reviewed automatically and Google rejects that hold; for those the call fails with a clear error and changes nothing, and you must opt in with `sendForReview=true` to commit it to Google review. Opting in never cancels a review already in progress. With managed publishing on in the Play Console, approved changes still do not go live until you publish them.
- Writes are limited to `internal`, `alpha`, `beta` and `production`. On `production` the server only saves a **draft** and commits with `changesNotSentForReview=true`: nothing is sent to Google review or reaches users until a human clicks "Send for review" in the Play Console. Only draft releases can be edited there. `promote_release` only does `internal` → `alpha`, `internal` → `beta`, `alpha` → `beta`. The rules are enforced in the request types and client, not only in the tool schema.
- Every write is a **dry run** unless `confirm=true` is passed. A dry run validates input only and never contacts Google.
- The version code is read from the uploaded file, not supplied by the caller.
- Required arguments fail with an error; there are no silent defaults.
- A release note over 500 characters in any language is rejected even in a dry run, so it cannot fail only at the real upload.
- Existing drafts, staged and halted releases on a track are kept; a new completed release supersedes the previous completed one.

## What is this?

This MCP server provides tools to:
- Upload an AAB/APK to a testing track (`internal`, `alpha` or `beta`)
- Promote a completed release `internal → alpha`, `internal → beta` or `alpha → beta`
- Edit the release notes of an existing release
- Query the status of existing releases
- Read what the Play Console shows for one language of the store listing (texts, video, images)
- Replace the store listing images (icon, feature graphic, screenshots) in one or more languages in a single edit, saved as a draft (or sent to Google review with `sendForReview=true`)

Production is held back by design: uploads there are drafts that are not sent for review; the final step stays a human action in the Play Console.

## Available Tools

### 1. `deploy_app`
Uploads a new version to a track. On `production` it is saved as a draft and never sent for review.

**Parameters:**
- `packageName` (string): Application id (e.g., com.example.myapp)
- `track` (string): `internal`, `alpha`, `beta` or `production` (draft, not sent for review)
- `apkPath` (string): Absolute path to the `.aab` or `.apk` file
- `releaseNotes` (object, optional): Language tag to text, e.g. `{"en-US": "Fixes", "es-ES": "Correcciones"}`
- `inAppUpdatePriority` (integer 0-5, optional): Play in-app update priority; 4-5 marks the release urgent (apps may force an immediate update). Can only be set when the release is created. Omitted: not set.
- `confirm` (boolean, optional): Must be `true` to upload; default `false` (dry run)

### 2. `promote_release`
Promotes a completed release: `internal → alpha`, `internal → beta` or `alpha → beta`. Release notes and in-app update priority are kept; the result states the priority, flagged URGENT for 4-5.

**Parameters:**
- `packageName` (string): Application id
- `fromTrack` (string): `internal` or `alpha`
- `toTrack` (string): `alpha` or `beta`
- `versionCode` (integer): Version code of the release to promote
- `confirm` (boolean, optional): Must be `true` to promote; default `false` (dry run)

### 3. `update_release_notes`
Replaces the release notes of an existing release on a testing track.

**Parameters:**
- `packageName` (string): Application id
- `track` (string): `internal`, `alpha`, `beta` or `production` (drafts only)
- `versionCode` (integer): Version code of the release to edit
- `releaseNotes` (object): Language tag to text, e.g. `{"en-US": "Fixes", "es-ES": "Correcciones"}`
- `confirm` (boolean, optional): Must be `true` to update; default `false` (dry run)

### 4. `get_releases`
Lists the releases on every track (read-only), including `inAppUpdatePriority` when Play stored one.

**Parameters:**
- `packageName` (string): Application id (e.g., com.example.myapp)

### 5. `get_app_details`
Read-only. Everything the Play Console shows for one language: name, short and full description (each with its length and limit, counted like the Console: an emoji is 2), video, the icon, feature graphic and phone/tablet screenshots (count and limit, with each image's id, URL and sha256), plus the default language and contact details.

**Parameters:**
- `packageName` (string): Application id
- `language` (string): Play language tag, e.g. `en-US` or `es-419`. An unknown language fails and lists the available ones.

### 6. `replace_store_images`
Replaces **all** images of the given types in the given languages, in **one** edit (one commit, one review submission). For each `{language, imageType}` the current images are deleted and the files uploaded in order; other languages and types are untouched. All or nothing: if any step fails the edit is discarded and the current images stay.

**Parameters:**
- `packageName` (string): Application id
- `replacements` (array): one entry per language and image type (each pair once):
  - `language` (string): Play language tag, e.g. `en-US`
  - `imageType` (string): `icon`, `featureGraphic`, `phoneScreenshots`, `sevenInchScreenshots` or `tenInchScreenshots`
  - `imagePaths` (array of strings): absolute paths of the new `.png`/`.jpg` files, in display order. `icon` and `featureGraphic` take one; screenshots up to 8.
- `sendForReview` (boolean, optional): default `false` (held back from review). `true` sends the change to Google review; needed for apps Google reviews automatically.
- `confirm` (boolean, optional): must be `true` to write; default `false` (dry run)

Files are checked locally before anything is sent: real format, size in KB, and pixel size (icon 512x512 PNG up to 1 MB; feature graphic 1024x500 up to 15 MB; screenshots 320-3840 px per side, up to 8 MB, no transparency).

### 7. `get_store_listings`
Read-only. The title, short and full description of the store listing in every language. The answer can be large.

**Parameters:**
- `packageName` (string): application id

### 8. `list_subscriptions`
Read-only. The subscriptions with their base plans (id and state) and localized listings.

**Parameters:**
- `packageName` (string): application id


## Setup

### 1. Google Cloud and Play Console Setup

#### Step 1: Create a Google Cloud Console project
1. Go to [Google Cloud Console](https://console.cloud.google.com/)
2. Create a new project or select an existing one
3. Enable the Google Play Android Developer API:
   - Go to "APIs & Services" → "Library"
   - Search for "Google Play Android Developer API"
   - Click "Enable"

#### Step 2: Create a service account
1. In Google Cloud Console, go to "IAM & Admin" → "Service Accounts"
2. Click "Create Service Account"
3. Fill in the details:
   - **Name**: `play-store-mcp`
   - **Description**: `Service account for Play Store MCP operations`
4. Click "Create and Continue"
5. In "Grant this service account access to project", you don't need to assign specific roles
6. Click "Done"

#### Step 3: Generate the service account key
1. In the service accounts list, find the one you just created
2. Click on the service account email
3. Go to the "Keys" tab
4. Click "Add Key" → "Create new key"
5. Select "JSON" as the key type
6. Click "Create"
7. A JSON file will download - this is your `service-account-key.json`

#### Step 4: Configure permissions in Google Play Console
1. Go to [Google Play Console](https://play.google.com/console)
2. Select your developer account
3. Go to "Users and permissions"
4. Click "Invite new users"
5. Add the email of the service account
6. Click "Invite User"
7. Configure the necessary permissions:
   - **App permissions**: Select the apps it can manage
   - **Account permissions**: Grant "View app information" and the permissions under "Versions"

More permissions may be required when new features are released.

### 2. MCP Client Configuration

Add the following configuration to your MCP configuration file:

```json
{
  "mcpServers": {
    "play-store-mcp": {
      "command": "java",
      "args": [
        "-jar",
        "/path/to/play-store-mcp-all.jar"
      ],
      "env": {
        "PLAY_STORE_SERVICE_ACCOUNT_KEY_PATH": "/path/to/service-account-key.json"
      }
    }
  }
}
```

### Environment Variables

- `PLAY_STORE_SERVICE_ACCOUNT_KEY_PATH`: Path to the service account JSON file (required). The file must not be readable by group or others (`chmod 600`); the server refuses to start otherwise.

## Building

Clone and build (a JDK is required):

```bash
git clone https://github.com/develop4God/play-store-mcp.git
cd play-store-mcp
```

To build the project:

```bash
./gradlew clean build -x test
```

This will generate the JAR file at `build/libs/play-store-mcp-all.jar`.

Run the tests with `./gradlew test` (they use a fake publisher: no credentials or network needed).

## Usage

Once configured, you can use the tools from any compatible MCP client.

Some samples of prompts are:

If you want to get the current releases of the App:

> Let me know what versions of com.example.myapp are released in the Play Store.

To release a new version of the App to the beta (open testing) channel, you can say:

> Upgrade the version of the App, build the AAB, and upload it to the beta channel.

Every write first answers as a dry run; confirm it to execute.

## Requirements

- Java 17 or higher
- Google Play Console developer account
- Google Cloud project with Play Developer API enabled
- Applications already published in Play Console (at least as drafts)

## Limitations

- Only supports APK and AAB files
- Requires applications to be already configured in Play Console
- Service account permissions must be configured manually in Play Console

## Troubleshooting

### Error: "Service account key not found"
Verify that the path in `PLAY_STORE_SERVICE_ACCOUNT_KEY_PATH` is correct and the file exists.

### Error: "The caller does not have permission"
Ensure the service account is properly configured in Google Play Console with the necessary permissions.

### Error: "Service account key file must not be accessible by group or others"
Run `chmod 600` on the key file; the server refuses to start while group or others can read or write it.

### Error: "Package name not found"
Verify that the package name is correct and the application is configured in Play Console.

## Verification

- The committed `gradle-wrapper.jar` matches Gradle's official 8.14.3 checksum (`7d3a4ac4de1c32b59bc6a4eb8ecb8e612ccd0cf1ae1e99f66902da64df296172`).
- No credentials are stored in the repository or its history; the service account key lives outside it and `*.json` is git-ignored.
- CI runs a [gitleaks](https://github.com/gitleaks/gitleaks) secret scan over the full git history on every push, pull request and weekly (`.github/workflows/security.yml`).
- The production hold (draft + `changesNotSentForReview`) is implemented per the Play API, but it is not covered by an automated test because it needs the live API. Check the first production upload in the Play Console to confirm it shows as saved and not sent for review.

## Acknowledgements

Built on [devexpert-io/play-store-mcp](https://github.com/devexpert-io/play-store-mcp) by DevExpert. If you find this useful, please also star the original.

## License

This project is licensed under the MIT License - see the [LICENSE](LICENSE) file for details. The original copyright notice (© 2025 DevExpert) is preserved, as the license requires.