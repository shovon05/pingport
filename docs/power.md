# Power and Performance Measurements (Phase 10)

Status: `PENDING OWNER TEST` (no numbers recorded yet; run for 24 h of normal use
before filling in this table).

## Mac (`ams`)

| Metric | Value | Command |
|---|---|---|
| Elapsed runtime | PENDING | `ps -o pid,etime,time,%cpu,%mem,comm -p <pid>` |
| Cumulative CPU time | PENDING | same as above |
| Activity Monitor Energy Impact | PENDING | Activity Monitor → Energy tab |

## Phone (`com.android.ams`)

| Metric | Value | Command |
|---|---|---|
| Wake locks | PENDING | `adb shell dumpsys batterystats com.android.ams` |
| Periodic wakeups / alarms | PENDING | `adb shell dumpsys alarm \| grep com.android.ams` |
| Estimated power / CPU time | PENDING | `adb shell dumpsys batterystats com.android.ams` |
