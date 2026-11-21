# Human environment change: PyYAML for check.sh gate G6 (recorded by the orchestrator, 2026-11-19)

- Cause of the G6 failure in agent-report-02.md: the `python3` on PATH is Homebrew's (`/home/linuxbrew/.linuxbrew/bin/python3` -> Cellar python@3.15/3.15.2, symlink dated Nov 16). It has no PyYAML. Ubuntu's `/usr/bin/python3` (3.14) already has `python3-yaml` 6.0.3 through apt, but it is not first on PATH.
- Human action, from the session terminal: `python3 -m pip install --break-system-packages pyyaml`, which reported "Successfully installed pyyaml-6.0.3" (wheel cp315).
- Orchestrator check: `python3 -I -c "import yaml, sys; print(sys.version.split()[0], yaml.__version__)"` printed `3.15.2 6.0.3`.
- No repository file changed. A future Homebrew Python upgrade may need the same install again.
