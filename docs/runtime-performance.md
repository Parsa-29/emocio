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

## Claude Native Remote Control, 27 December 2026

Emocio_API_36, timezone UTC+4. No further model requests were made during the transport investigation. The original task selected **Other machines → (none) → starter**, which opened a new session while another session was already connected.

| Local time | Observation |
| --- | --- |
| 12:31:00 | Screen off |
| 12:33:39 | Sent one prompt. New session reported Offline and then Remote Control disconnected. |
| 12:38:46–12:39:56 | Three brief diagnostic wakes. No marker yet. |
| 12:42–12:45 | Reconnection observed, then the project branch and command requests appeared. The user-facing client required two one-time approvals. |
| 12:46:27 | Guest file creation time. The Python check returned 0. Both verification hashes matched. |

The 768 seconds include remote startup, connection recovery, manual approval latency and command execution. Only the endpoints are known precisely. Do not assign the whole interval to model time, or subtract heartbeat gaps as if they were exact CPU stalls.

* The app and Linux processes retained the same PIDs. The first 14 in-window heartbeat intervals before the diagnostic wakes had a median of 20.04 s and maximum of 20.26 s (nominal 20 s). Three later intervals exceeded 30 s, reaching 47.44 s. The VM uses TCG with two virtual CPUs and 1536 MiB of RAM, without KVM. No physical-device comparison exists.
* Android later reported light idle with effective network blocking NONE for the foreground app. This observation does not rule out earlier connectivity or provider problems. No transport traces were captured during the original prompt.
* For the next user-approved live comparison, open the already-created session in the [Claude session list](https://code.claude.com/docs/en/remote-control) before testing a new session separately. Keep the screen off, check the last wake timestamp at both ends, and record send, first connected, first tool, each authorization, and guest file creation. Keep manual permissions. Do not resend an outstanding request.

### Offline transport regression

Use `python3 -I -B tools/measure-tunnel.py`. It uses Unix socket pairs only. One stream stops reading for 700 ms, another waits for a two-byte reply. The old guest loop performed synchronous downstream writes while reading the shared transport. The second reply waited for the first client. In an eight-stream reproduction it waited the full 10 s socket timeout.

With a dedicated drain per admitted stream, the pending buffer is capped at 256 KiB per client plus one in-flight chunk. An overflowing client is disconnected. A normal close drains queued bytes in order. Admission is still capped at eight sockets. Host allowlists, TLS validation and permissions are unchanged. Across five trials the blocked median fell from 705.723 ms to 1.670 ms in the initial local probe. A later run under heavy Mac load measured 19.256 ms. The unloaded control medians in the first comparison were 0.019 and 0.054 ms respectively. These socket measurements cannot establish whether backpressure occurred during the real Claude session.

The checked-in probe was also run consecutively against both revisions. Median control times were 0.158 ms before and 0.460 ms after. Median slow-reader times were 706.203 ms before and 7.828 ms after. The extra worker has a cost, especially for uncongested tiny replies. This is a local socket benchmark of the guest code on macOS.

### Headless Android result

`SleepingTunnelTest` is opt-in. Use only an isolated debug test package on Emocio_API_36 with the screen already off. Record system_server PID and dumpsys power last wake time before and after. If either changes, discard the run. Do not run the activity-based suite in this mode. After installing both isolated APKs, run the following on the verified serial.

```sh
adb -s emulator-5580 shell am instrument -w -e sleepingTunnel yes -e class dev.emocio.SleepingTunnelTest dev.emocio.uitest.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5580 shell logcat -d -s EmocioFrames:I
```

Each measurement transmits and reads back 512 frames with 512-byte payloads on a private socket pair. The two writers alternate order after warmup. The reader checks every header, ID and payload. No network or account is used. The JVM test separately verified 14 output calls became four for two control frames and two data frames, with identical bytes.

| Series | Old median ms | New median ms |
|---|---:|---:|
| 1 | 444.271 | 487.493 |
| 2 | 24.849 | 11.418 |
| 3 | 34.059 | 16.492 |
| All 15 paired trials | 103.035 | 22.764 |

The new writer was faster in 13 of 15 pairs. One additional runner launch failed to attach before taking any measurements. The three completed runs retained system_server PID 16410 and the same last wake timestamp with power Asleep. The large variance limits generalization. These results cover Android socket framing only, not a full guest launch, an internet request, a physical phone or a new Claude task.

### Separate system failure during build

After the original successful Claude task, under severe Mac load while compiling the local test builds, the last logged AC ALIVE was at 12:58:34.944. The main VM session ended with InterruptedIOException at 13:15:21.463. LocalRuntime has an 85-second heartbeat deadline but the logs do not prove it caused this exit. Android's system watchdog subsequently reported a blocked monitor for 777 seconds at 13:41:28 and a blocked main thread for 67 seconds at 13:44:10. System services restarted and the screen became awake. The display was put back to sleep at 13:47 before the isolated install and benchmark. This invalidates any claim that the entire investigation was one uninterrupted sleep test. There was no manual emulator reboot. The primary VM was left stopped. The four starter fixtures were verified on disk, including both agents’ markers. No main APK update or new account request occurred.
