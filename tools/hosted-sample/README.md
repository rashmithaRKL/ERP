# Disposable sample counters

This helper is separate from the application build. Only the hosted, private sample container loads it. Keep it out of deployments that handle real sales. It simulates cash counts for the two fixture users at the Cake and Front counters. Never use the simulation to resolve a real shift.

Build with Java 21 from the repository root. Set `APP_JAR` to the absolute path of the executable Spring Boot JAR used for this deployment. Keep the compile directory outside the uploaded folder.

```sh
work=$(mktemp -d)
unzip -q "$APP_JAR" 'BOOT-INF/classes/*' 'BOOT-INF/lib/*' -d "$work"
classpath="$work/BOOT-INF/classes:$work/BOOT-INF/lib/*"
javac -proc:none -cp "$classpath" -d "$work/helper" tools/hosted-sample/SampleCounters.java
jar cf "$work/sample.jar" -C "$work/helper" .
javac -proc:none -cp "$work/helper:$classpath" -d "$work/check" tools/hosted-sample/CounterScheduleCheck.java
java -cp "$work/check:$work/helper:$classpath" lk.dexlanka.erp.pos.CounterScheduleCheck
```

The isolated container uses the `owner-sample` profile, local PostgreSQL and Spring Boot PropertiesLauncher with `-Dloader.path=/app/sample.jar`. It sets `DISPOSABLE_SAMPLE_STAGE` as follows.

- `seed` runs after all demo fixtures and closes their two simulated shifts through the standard session service. Assert zero open shifts for the shop before saving the snapshot.
- `check` restores into an isolated database, opens both counters, closes and reopens them. Assert two open shifts and discard that database.
- `serve` restores the original snapshot and opens shifts using the current Colombo date. On a continuously running container, same-day close starts at 23:59:30 and the next shifts open at 00:00. Both jobs retry twice at ten-second intervals. Finish demo checkout before the half-minute changeover. Refresh a tab left open overnight.

Only the designated owner at Cake and the sample cashier at Front participate. Manual shifts on other registers still require normal close and recovery. A failed count, missing manager approval or a missed close must be investigated. No job recovers, reviews or backdates a shift. Restarting this isolated container discards sample changes and login sessions.
