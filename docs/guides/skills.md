# Skills and MCP settings

Transfer reviewed project instructions and skills separately from your source files. Use a disposable project copy named `demo-mac`, stop all writers and run the commands from the Emocio checkout. Keep staging outside the project.

## Inspect the harness

```sh
python3 -I -B tools/harness/migrate.py scan demo-mac
python3 -I -B tools/harness/migrate.py stage demo-mac reviewed-stage
python3 -I -B tools/harness/migrate.py auth reviewed-stage
```

Inspect the manifest and every payload. Instructions can change agent behavior. Review supporting files before using `--with-references`. Never copy a home directory, browser cookies, login tokens or private keys.

## Check the target

Transfer the reviewed stage using the [harness procedure](https://github.com/Parsa-29/emocio/blob/main/tools/harness/README.md). In the Linux guest, inspect compatibility and preview the import into an existing test project.

```sh
emocio harness compatibility /run/incoming
emocio harness import /run/incoming /projects/shop --diff
```

Check missing references, platform dependencies and destination paths. Apply only the reviewed digest using `--apply` in place of `--diff`. Before discarding the stage, run `emocio harness check /run/incoming /projects/shop`.

## Enable deliberately

Imported MCP descriptions stay disabled. Reconnect each trusted provider separately. The optional [local Emocio MCP server](api.md) has its own grant. For a setup assistant, review the [Emocio skill](https://emocio.dev/SKILL.md) before using it.
