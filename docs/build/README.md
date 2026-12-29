# Build, packaging, scripts and installers

| Path | What |
|---|---|
| `pom.xml` | Maven build of the agent (Java 21). `mvn test`, `mvn package` |
| `Makefile`, `mk/linux.mk`, `mk/windows.mk` | the daily tasks (`make help` lists them): `setup`, `build`, `test`, `db-test`, `package`, `start`, `stop`, `login`, `clock-in`, `link`, `autostart`, ...; Windows equivalents `install-win`, `setup-win`, `windows-collectors-on`. The Makefile picks the platform file |
| `scripts/dist.sh` | Linux/macOS package with a bundled Java runtime (`jpackage`) into `dist/keyring-agent-<version>-<os>-<arch>/` |
| `scripts/Package.java` | the same packaging on Windows (`java scripts\Package.java`); `package-windows.ps1` and `package-macos.sh` are its helpers |
| `scripts/run-cli.sh`, `run-ui.sh`, `classpath.sh` | run the CLI or window from the source tree (Linux/macOS) |
| `scripts/windows/` | PowerShell used by `make *-win` and `setup.exe`: `keyring.ps1` (the steps), `common.ps1`, `ci-helpers.ps1`, `test-common.ps1` (self-tests) |
| `scripts/test-live-consent.sh`, `test-screenshot-renewal.sh` | shell checks of consent prompts and screenshot renewal |
| `installer/` | Go source of the unsigned Windows `setup.exe` (a launcher that runs the same `keyring.ps1` steps in the same order, with a GUI in `installer/gui/`). `installer/build.sh` builds it; `setup.exe` in the root is the built result and is tracked in git |
| `config/keyring.sample.properties` | template of the agent settings file `~/.keyring-agent/keyring.properties` (project URL, **publishable** key, collector intervals, logs, offline days). Never commit the real file |
| `.github/workflows/ci.yml` | CI (see `docs/tests/README.md`) |
| `dist/`, `target/` | build output, git-ignored |

Notes
- Packages are **unsigned development builds**, not installers. There is no MSI, notarised macOS build or auto-update. Build on the OS you target.
- The agent's runtime needs the Linux tools listed in `docs/agent/README.md` section 1; `make deps-check` reports what is missing and `make setup` installs it.
- Windows: `docs/platforms/windows-installation.md` and `docs/platforms/`.
