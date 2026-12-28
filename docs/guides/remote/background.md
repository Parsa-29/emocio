# Background operation

In the emulator, leaving the terminal with **Back** keeps Linux running. **Stop** requests shutdown. A reboot ends the guest processes.

## Test with the display off

Start a remote session on a sample project. Submit one request to write a unique test file. Turn the Android display off, return later and verify the file in the guest. Check the result before sending another request to avoid duplicate work.

## Recover a connection

`emocio health` reports local service state. Check the provider separately. After signing in, `emocio supervise claude` or `emocio supervise codex` can retry a failed transport up to twice. Ctrl+C stops supervision. Tasks are never automatically resubmitted by this wrapper.

## Always-on lab

For a trusted browser in the relay lab, enable Always-on on Android. After a reboot, unlock Android once to allow terminal startup. Network recovery can preserve a running shell. After a reboot you must check the session and account again. Disable Always-on and stop Linux to end the exercise. Continuous operation on physical devices remains unverified.
