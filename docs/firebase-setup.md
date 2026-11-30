# Connect your own Firebase project

This developer build uses Firebase AI Logic with the **Gemini Developer API**. Live suggestions and rewrites require cloud opt-in, an owner-confirmed Spark project and a successful App Check preflight.

## Set up Firebase

1. In your own Firebase project, verify the **Spark** plan and enable Firebase AI Logic with **Gemini Developer API** as its backend. The app requests **gemini-3.5-flash-lite**. Check model availability and quotas for your project. The local Spark confirmation is an owner declaration. Firebase controls the actual plan and usage limits. [Firebase setup](https://firebase.google.com/docs/ai-logic/get-started) · [Models](https://firebase.google.com/docs/ai-logic/models) · [Pricing](https://firebase.google.com/docs/ai-logic/pricing)
2. Register the Android client as **dev.suggestanywhere.competition**. Keep the standard Android Firebase configuration in a private folder. Create a separate flat JSON file named **competition-firebase.json** in that folder with these five fields. Replace every placeholder with the value for the registered client and confirm Spark before using the file.

~~~json
{
  "packageName": "<registered Android package>",
  "projectId": "<project_info.project_id>",
  "appId": "<matching client.client_info.mobilesdk_app_id>",
  "androidApiKey": "<matching client.api_key.current_key>",
  "ownerConfirmedSpark": true
}
~~~

Use the Android client API key. Firebase manages the Gemini backend key for this integration. The app looks for this flat config in its own **no_backup** directory. See [Firebase AI Logic production guidance](https://firebase.google.com/docs/ai-logic/production-checklist).

3. Install your locally built debug APK on a development device. From a machine with Android Platform Tools, copy the flat config straight into private app storage via **run-as**. Replace **PRIVATE_CONFIG_DIRECTORY** in the command with the folder you chose.

~~~sh
adb shell -T "run-as dev.suggestanywhere.competition sh -c 'umask 077 && mkdir -p no_backup && cat > no_backup/options.tmp && mv no_backup/options.tmp no_backup/competition-firebase.json'" < "PRIVATE_CONFIG_DIRECTORY/competition-firebase.json"
~~~

Open **Suggest Anywhere** and tap **Check local config**. A verified result confirms the file shape, matching package and owner’s Spark declaration. If you change Firebase projects, restart the app process after copying the replacement file.

## Verify App Check privately

1. Set up App Check for your registered Android client and keep enforcement for Firebase AI Logic enabled. Turn on **Allow Firebase cloud suggestions** and tap **Check App Check** to initialize the installation’s debug provider.
2. Privately find the installation’s debug token in Android Studio Logcat or ADB logs using Google’s guide. In Firebase Console, open **App Check → Apps → this Android app → Manage debug tokens** and register that token. Restrict it to private development and revoke it when done. [Firebase App Check debug provider](https://firebase.google.com/docs/app-check/android/debug-provider)
3. Tap **Check App Check** again. After it says ready, try **Suggest** with fictional text in an ordinary field. A successful request shows **Firebase · cloud** and the number of drafts selected in Settings. If it fails, check the local config, consent, attestation and the project’s model availability and quota.

The debug provider is for trusted development installations. A production app needs a production provider such as Play Integrity. [Firebase App Check with Play Integrity](https://firebase.google.com/docs/app-check/android/play-integrity-provider)
