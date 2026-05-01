# GTNH DH Test Harness

Client-only Forge 1.7.10 automation mod for testing Distant Horizons in the cloned
`GT_New_Horizons_2.8.3_DH_Test` Prism instance.

The harness is idle by default. It runs only when the game is launched with:

```text
-DgtnhDhHarness.autorun=true
```

The matrix runner installs the jar into the DH test instance, applies each config
case, launches Prism, waits for completion, and collects logs/screenshots under
`/var/home/jhein/Projects/DistantHorizonsStandalone/dh-test-runs/`.
