## Install

| Computer | File |
|---|---|
| Windows 10 or 11 | `TanoOps-{{VERSION}}-windows-x64.msi` |
| Mac with Apple silicon (M1 or later) | `TanoOps-{{VERSION}}-macos-arm64.dmg` |
| Mac with an Intel processor | `TanoOps-{{VERSION}}-macos-x64.dmg` |

Not sure which Mac you have? Apple menu → About This Mac: "Chip: Apple M…" is Apple silicon,
"Processor: Intel" is Intel.

These installers are **not signed** yet, so your computer warns you the first time:

- **Windows:** the installer installs for your account only (no administrator needed). If
  SmartScreen says "Windows protected your PC", click **More info → Run anyway**.
- **Mac:** open the `.dmg` and drag TanoOps to Applications. The first time, **right-click
  TanoOps → Open**, then **Open** again. After that it opens normally.

To check a download, compare its SHA-256 with `SHA256SUMS.txt`:

- Windows (PowerShell): `Get-FileHash .\TanoOps-{{VERSION}}-windows-x64.msi`
- Mac (Terminal): `shasum -a 256 ~/Downloads/TanoOps-{{VERSION}}-macos-*.dmg`

`TanoOps-{{VERSION}}-sbom.cdx.json` lists every library inside (CycloneDX).
