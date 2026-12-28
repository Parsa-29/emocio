# Claude Code

Start with the [sample project](../quickstart.md). In Studio choose **Install Claude Code**, or run `setup-claude` in the Linux terminal. Installation requires internet access.

## Sign in and run locally

```sh
emocio use starter
emocio login claude
```

Complete the provider sign-in yourself. Keep sign-in links and codes private. Then check the account and launch the client.

```sh
emocio status claude
emocio run claude
```

## Control from another device

Exit the interactive client first. For an account with Remote Control access, run `emocio remote claude`. Open the session shown by the CLI in the official client. Review the selected project before sending a task. Use Ctrl+C in the terminal to stop the foreground session.

For a test, ask for a new file named `claude-trial.txt` containing a unique word in the sample directory. Confirm it with `cat /projects/starter/claude-trial.txt`. A connected indicator alone cannot verify execution.

See [Claude Remote Control](https://code.claude.com/docs/en/remote-control) for account requirements and [access controls](../security.md) to end access.
