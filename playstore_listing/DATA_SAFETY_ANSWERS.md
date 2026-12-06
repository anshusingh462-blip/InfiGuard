# Google Play Console Data Safety Answers

- **Does your app collect or share any of the required user data types?** Yes (Phone number optional, Contacts optional if user opts in, Device/App IDs via AdMob).
- **Is all user data collected encrypted in transit?** Yes (TLS/WSS + Ed25519 + X25519 E2EE).
- **Do you provide a way for users to request that their data be deleted?** Yes (in-app "Delete All Data & Unlist Name" button).
- **Contacts:** Optional, only hashed Argon2id + sanitized labels if user explicitly opts in via Prominent Disclosure. Never sold.
- **Device or other IDs:** Collected by Google Mobile Ads SDK (`npa=1` non-personalized mode).
