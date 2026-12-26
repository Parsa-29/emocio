# Emocio_API_36 performance notes

The primary test device was the same 1080 × 2340 Android 16 virtual device, with four cores and 4 GiB of RAM. The Apple M3 host was under varying load throughout. No physical device was used.

## What the stalls show

The two earlier Android input timeouts affected focus and keyboard delivery. Android reported 94% and 93% total CPU usage during the respective diagnostic windows. System UI also had delayed frames. The incident report contains kernel wait states for the app, without a full app Java stack establishing an application deadlock. A specific blocking call cannot be inferred from these samples.

The software path used SwiftShader. The host path was confirmed with SurfaceFlinger as Apple M3 Metal. The Linux VM still uses QEMU TCG in Android. The host graphics flag changes how Android renders its UI. It does not hardware-accelerate the inner guest CPU.

## Scroll experiment

For each trial clear only the app's frame statistics, then perform two up/down swipe pairs on the main report. See `tools/measure-runtime.sh`. Values are Android gfxinfo frame times in milliseconds. Each cell contains the first and second trial. Lower is better. Discard a trial if the ANR dialog interrupts it. Different UI content when Linux is running, variable host load, emulator cold starts and small samples limit comparisons.

| APK | Renderer | Guest | Frames | Median ms | p95 ms |
|---|---|---|---:|---:|---:|
| 86e6a45 | SwiftShader | stopped | 20 / 19 | 950 / 1200 | 2650 / 1900 |
| 86e6a45 | host | stopped | 53 / 124 | 93 / 40 | 400 / 85 |
| 86e6a45 | host | ready | 84 / 114 | 57 / 38 | 133 / 93 |
| Service build | host | stopped | 148 / 106 | 30 / 42 | 89 / 133 |
| Service build | host, high load | ready | 38 / 61 | 133 / 89 | 300 / 700 |
| Service build | host, lower load | ready | 159 / 158 | 27 / 34 | 53 / 73 |

An old software-rendered trial with Linux running was interrupted by an ANR. On the updated build, System UI itself displayed an ANR before the first scroll. No swipes from the interrupted attempts count toward the table. The one-minute host load average was 16 and 14 at the two updated stopped trials. It was 127 to 97 on the high-load ready pair, when one interval between guest heartbeats grew to 64 seconds. Load average is a count of demand on the Mac, not CPU percent. Heavy host load was also observed with the AVD stopped.

The largest observed difference came from using host graphics on the original APK. Repeated samples on the same renderer vary too much to quantify a speedup due to app code alone. Running the AVD with `-gpu host` is a launch setting on this Mac. See the [emulator graphics guide](https://developer.android.com/studio/run/emulator-acceleration). Treat the remaining slow frames and the nested VM cost as open issues.

## Background session

On the existing installation, a preserving update kept the 128 MiB volume and app UID 10224. Started Linux from the report, allowed notifications, pressed Home, and turned the screen off. Android reported the private service in the foreground with the screen asleep. The app and VM shared the same UID.

| Milestone | Seconds since button-triggered startup |
|---|---:|
| Runtime files prepared on update | 14.0 |
| ARM64 Linux | 16.8 |
| Git | 17.4 |
| Docker 28.3.3 | 38.9 |
| Codex CLI 0.180.0 | 42.9 |
| Ready | 56.0 |
| Online and idle | 57.9 |

The CPU wake lock was held at startup and released at Online. The same VM produced heartbeats at 76.3, 96.3 and 116.5 seconds with the display still asleep. The notification reopened the report with the same VM process. Boot varies with host load and file preparation. A previous boot on host graphics took about 274 seconds. These are observations, not startup guarantees.

## Idle resource cost

The repeated ready scroll had a one-minute Mac load average of 24 to 22 and 22/159 and 25/158 janky frames. The high-load pair had 38/38 and 53/61. The service moves project parsing off the UI thread and batches intermediate previews every 100 ms. The scroll test exercises the report, not the live project stream.

For idle CPU, sample the VM child alone with the report visible and no scrolling. Divide the change in user plus system ticks by CLK_TCK (100) and elapsed emulator uptime. The old build used 180 ticks over 20.13 s (8.9% of one core). The updated build used 125 over 20.04 s (6.2%). Each is a single short sample. The updated high-load sample was unreliable because even collecting the second set of counters stalled. The app process accumulated zero ticks during the lower-load interval. VM resident memory stayed near 946 MiB in both builds (4 KiB pages). This does not measure battery drain or phone capacity.

On restart the first short sample rose to 33.7% (676 ticks in 20.04 s). A later minute averaged 10.5% (632 ticks in 60.17 s), with only one app tick. The guest now waits for serial input or a heartbeat while idle instead of waking four times a second. The VM as a whole does not yet show a consistent CPU reduction.

## Stop and recovery

The notification Stop action took the regular shutdown path. Logs confirmed workspace unmount and session close. The service and VM exited, and the shutdown wake lock was released in about 0.7 seconds.

After the clean stop, force-stopped the Android process, opened the app and pressed Start Linux again. The new process went online after 36.4 seconds. The saved shipping workspace reported the same Git head `d2b1dae6cf` and corrected status before and after. The exported files matched byte for byte. Both the local sample and the separate host verifier returned `PASS 6` on both checks. There were no Emocio ANRs in the available ActivityManager log for the updated run.

This checks a short background boot and idle period plus clean recovery. It does not establish overnight operation, Doze survival, crash recovery during writes, Play eligibility, or a signed-in model turn. A force-stop ends the session. Credentials do not survive a restart. No model task was submitted.

## Next measurement

Run matched batches on an otherwise idle Mac, separately tracking scroll performance, guest CPU after warm-up and time to first project output. Capture a system trace if input stalls recur. Measure actual phone thermals and battery separately only after the emulator phase.
