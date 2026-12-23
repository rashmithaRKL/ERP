---
id: telemetry.import-observations
title: Import work-center telemetry observations
module: TELEMETRY
page: /settings?tab=telemetry
roles: ADMIN
keywords: telemetry, import telemetry, machine data, machine log, observations file, JSON import, sensor data, machine states
---
An administrator imports a JSON file of observed machine states for one work center. The file is previewed first, and only new observations are recorded.

1. Open Administration and choose the Telemetry imports tab.
2. Pick the Work center.
3. Enter a Source key (for example line-a-log). Reuse the same key for files from the same source.
4. Choose the Observations file (JSON, up to 200 observations and 128 KB).
5. Choose Preview import and check Rows checked, Ready to record and Already recorded.
6. Choose Confirm import.

Each record needs only eventId, observedAt (with a time-zone offset) and state. State values are RUNNING, IDLE and STOPPED. A repeated event ID is counted as already recorded, not imported twice.

---
id: telemetry.history
title: Review the telemetry import history
module: TELEMETRY
page: /settings?tab=telemetry
roles: ADMIN
keywords: telemetry history, recent observations, imported observations, telemetry log, observation history
---
Recent observations lists every imported observation, newest imports first, with the work center, source, event ID, observed state and the observed and received times. Times are shown in UTC.

1. Open Administration and choose the Telemetry imports tab.
2. Scroll to Recent observations.
3. Use Filter history by work center to see one work center, and Clear filter to see all again.

The workspace-wide history is for administrators only.

---
id: telemetry.work-center-observations
title: See a work center's telemetry observations
module: TELEMETRY
page: /machines
roles: ALL
keywords: work center telemetry, machine observations, machine history, telemetry on work center, imported states
---
Each work center's drawer shows the telemetry observations imported for it, newest imports first, to every role that opens Work centers.

1. Open Work centers.
2. Choose Maintenance & history on the work center.
3. Read its telemetry observations: observed time, event ID, source and import time.

Administrators also get Manage telemetry imports, which opens Administration filtered to that work center. Imported observations are kept as a separate history; work-center statuses still follow recorded work, not telemetry.
