# Projects and Git

The terminal keeps projects under `/projects`. Your selection survives a clean restart. Start in a disposable repository.

## Select a project

```sh
emocio list
emocio use starter
emocio where
cd /projects/starter
git status --short
```

Use `emocio new demo` for a new Git repository or `emocio clone OWNER/REPO` for a public shallow GitHub clone. Replace the placeholder with a real owner and repository. Review instructions and dependencies before running any downloaded code.

## Isolate a change

In a repository with a commit, `emocio worktree trial` creates a separate worktree and branch using an unused name. Check `emocio where` and select the intended project before starting an agent. Inspect `emocio diff` and `git status --short` to include new files in your review.

## Keep your work

Stop Linux cleanly before changing modes. The [GitHub workspace](github.md) uses a separate disk. Clearing app storage or uninstalling removes both disks. Save an independent, reviewed copy first.
