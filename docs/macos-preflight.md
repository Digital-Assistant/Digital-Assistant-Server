# Pre-flight check on macOS

`./pre-flight-check.sh` runs on macOS after `brew install bash coreutils jq`. Without `coreutils` it still runs, but
without time limits on its network probes.

## What the script needs

Stock macOS has no `timeout` command. Homebrew `coreutils` installs it as `gtimeout`.

| Tool | Install | Why |
|---|---|---|
| `bash` | `brew install bash` | The scripts target a current Bash. macOS ships Bash 3.2. |
| `gtimeout` | `brew install coreutils` | Limits the TLS probe and the port probes to a few seconds. |
| `jq` | `brew install jq` | The workspace guide lists it as a macOS prerequisite. |

The script picks `timeout` first and `gtimeout` second. See `pre-flight-check.sh`, function `run_with_timeout`.

## Without coreutils

The script prints this hint once, near the start:

```text
No timeout command found; running checks without a time limit.
Install coreutils on macOS: brew install coreutils
```

Then it runs every check without a time limit. It does not fail because of the missing command.
A port that never answers can make a probe wait longer than usual. Install `coreutils` to restore the limits.

## More

- What each check does: [preflight-check.md](preflight-check.md).
- Full macOS and Windows (WSL 2) setup and the per-OS checklist: [cross-platform verification][ws-guide] in the
  workspace.

[ws-guide]: https://github.com/Digital-Assistant/udan-workspace/blob/dev/docs/cross-platform-verification.md
