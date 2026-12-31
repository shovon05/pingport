# Power and Performance Measurements (Phase 10)

Status: `PENDING OWNER TEST` (no numbers recorded yet; run for 24 h of normal use
before filling in this table).

## Mac (`pingport`)

| Metric | Value | Command |
|---|---|---|
| Elapsed runtime | PENDING | `ps -o pid,etime,time,%cpu,%mem,comm -p <pid>` |
| Cumulative CPU time | PENDING | same as above |
| Activity Monitor Energy Impact | PENDING | Activity Monitor → Energy tab |

## Phone (`com.shovon05.pingport`)

| Metric | Value | Command |
|---|---|---|
| Wake locks | PENDING | `adb shell dumpsys batterystats com.shovon05.pingport` |
| Periodic wakeups / alarms | PENDING | `adb shell dumpsys alarm \| grep com.shovon05.pingport` |
| Estimated power / CPU time | PENDING | `adb shell dumpsys batterystats com.shovon05.pingport` |
