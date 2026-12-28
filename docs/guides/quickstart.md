# Run your first project

Start Linux and wait for an empty shell prompt. A fresh terminal disk includes a Git project named `starter`. The following check stays on the device.

## Verify the guest

```sh
uname -s
git --version
emocio list
emocio use starter
emocio where
```

Expect `Linux`, a Git version and the selected path `/projects/starter`. On an existing disk, check the project list before selecting anything. If the sample is missing, see [troubleshooting](troubleshooting.md).

## Run the sample

```sh
cd /projects/starter
cat sample.py check.py
python3 check.py && echo "Starter passed"
```

Review the files before running Python. The original check expects `total(5, 3)` to equal `15`. A successful run prints `Starter passed`. Selecting a project with `emocio use` does not change your current shell directory.

## Try an agent

Sign in to [Claude Code](agents/claude-code.md) or [Codex](agents/codex.md). In the interactive client, try this prompt on the sample only.

> Read sample.py and check.py. Explain what is tested and suggest one missing edge case. Leave the files unchanged.

Check the response and run `emocio diff` in the shell. Provider usage limits apply. Use **Back** to return to server controls and **Stop** when finished.
