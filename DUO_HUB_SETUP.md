# Duo Hub setup
1. Firebase console: create a project, add Android app `com.zentro.duoturbo`.
2. Enable Authentication > Anonymous, and create a Realtime Database (us-central1).
3. THEN download google-services.json (so it contains the database URL) into `app/`.
4. Upgrade to the Blaze plan (needed for Cloud Functions), then run:
   `cd functions && npm install && cd .. && firebase deploy --project YOUR_PROJECT_ID`
5. Install on both phones, join the same code, test a ring with the partner's phone locked.
Use a hard-to-guess code: anyone who knows it can take an empty slot.

## V13 additions
* Redeploy rules + functions: `firebase deploy --only database,functions` (adds `/open` and `/blocks` rules and the `openDuoRing` / `openDuoVoice` functions).
* Prefer Appwrite instead? See "Appwrite quick setup" in README.md and use Duo Settings > Backend Engine.
