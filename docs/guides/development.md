# Packages and Docker

The terminal is an ARM64 Alpine guest. Check tools and resources before installing packages.

```sh
emocio tools
emocio space
emocio plan
emocio dev
emocio dev verify
```

## Restore dependencies

Read the proposed commands, lockfile conflicts and missing tools. Static checks can detect syntax and configuration issues. Run the project's own tests separately after reviewing its source.

To add an allowed package, for example Node.js, review the package and then run `emocio install nodejs --confirm`. Check `emocio tools` again. Use `emocio dev restore --confirm` only on a trusted project after checking the plan. Package operations may contact external registries.

## Check the starter in Docker

Select `emocio use starter` and read `sample.py` and `check.py` in `/projects/starter`. Run `emocio container --confirm`. This sends just those two files to an isolated Python container with a read-only filesystem, no network and a 60-second limit.

The terminal has no general Docker socket. Arbitrary Compose deployments are outside this exercise.
