# Google Play Console Data Safety & Policy Declaration

- **Target Audience**: Ages 13+ (Not designed for children; complies with Google Play Families & AdMob policies).
- **Data Collected / Shared**:
  - **Phone Number**: Optional (only if user verifies SIM via loopback OTP for Caller ID). Encrypted in transit; user can delete anytime.
  - **Contacts**: Read locally in RAM only for allowlisting. Shared **only** if user explicitly opts in via Prominent Disclosure (unchecked by default), using salted Argon2id hashes and sanitized labels.
  - **Device or Other IDs (AD_ID)**: Used by Google Mobile Ads SDK in non-personalized mode (`npa=1`).
- **Restricted Permissions**: Zero restricted `SEND_SMS`, `RECEIVE_SMS`, `READ_CALL_LOG`, `BIND_NOTIFICATION_LISTENER_SERVICE`, or `IMEI`/`ICCID` access.
- **Emergency Safety**: Emergency & helpline numbers (`112`, `100`, `101`, `102`, `108`, `1930`, `911`) are hard-allowlisted and never blocked.
