# Dashboard and live preview in the local lab

Use the [sealed lab browser](sealed-relay.md) with a disposable profile and a synthetic project. Both controls are exclusive to the loopback lab. Start at an empty shell prompt. A terminal may be waiting for input in an editor or another program.

## Read guest status

Select **Dashboard** and **Run emocio overview**. Review and confirm the fixed command. The active project, uptime, available RAM and free space come from the Linux guest. The time displayed is when this browser received the report. Refresh manually after changing projects. The dashboard also offers **Agent health**, **List projects**, **Git changes** and **Developer tools**. Each command requires separate confirmation and sends its output to the terminal.

Reports use the terminal output stream. A program running in the guest can imitate a report. Treat the figures as informational and keep authorization decisions separate. Disconnecting clears them.

## Share a static page

Use an unused project name. In the Linux shell run

```sh
emocio new previewdemo
emocio dev init web --confirm
emocio preview index.html --confirm
```

Choose **Preview** in the connected browser. A changed page is sent on the next three-second check. Use a second editor or agent with access to the same project to change the HTML. A foreground watch stops after 15 minutes or when interrupted. Closing the browser preview only closes the view. Press **Ctrl+C** at the watcher to stop sharing.

For a separate stylesheet select it explicitly with `emocio preview index.html style.css --confirm`. A single reviewed `emocio snapshot index.html --confirm` can also offer a one-time preview. A reload or reconnect may require a fresh snapshot.

- Only share reviewed UTF-8 HTML and optionally CSS, up to 256 KiB combined. Changes to those files are shared until the watcher stops. Checks cannot detect all secrets.
- The guest rechecks path safety, links, size and contents before sharing each revision. Preview uses the existing encrypted snapshot stream, with no new listener.
- The browser waits for explicit opening, rebuilds supported presentational elements and uses an isolated sandbox with a restrictive content policy. Updates follow the same file names while the view is open. No scripts, external resources, navigation, forms or development server are supported. Appearance can differ from the original.
- The snapshot hash checks consistency. Terminal output can supply a new hash and content. Keep snapshots and terminal history private. A saved snapshot is plain JSON.
