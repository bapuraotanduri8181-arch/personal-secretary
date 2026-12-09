# TBR's Day (Android)

A personal daily planner: plan works by time, tick them off, see pending works, get a phone alarm at each work's time, a 9 pm "plan tomorrow" reminder, and printable Excel / Word reports (completed and pending side by side).

The app is a native Android shell (`app/src/main/java/com/tbr/daily`) around a local web UI (`app/src/main/assets/index.html`). Data is kept on the phone.

Every push to the `tbr-daily-android` branch builds the APK with GitHub Actions and publishes it to the `tbr-daily` release.
