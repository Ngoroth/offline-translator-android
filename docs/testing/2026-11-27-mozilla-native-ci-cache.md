# Mozilla native cache: Host checks evidence

**Task 2 status: local contract checked; hosted acceptance (A2/V2) blocked.** No authorized run of this workflow revision is available. No GitHub cache transfer, successful cold build, valid hit, consumer result or speedup is claimed here.

## Local check

The original Backlog-3 check used `python .cache/backlog3-protected/task2/check.py` in its source worktree. That worktree retains the probe, its `local-check.txt` transcript and the pre-edit workflow (SHA-256 `22b748168ee87110a8f019cd8f2eb800ef4cb1210755d3dc29d373585c94ea1d`). The probe used PyYAML and the project producer; it did not build JNI or exercise a third-party library.

- The original restore/save check covered the producer-named AAR, receipt and corresponding-source tarball. The integrated workflow also caches the `.symbols.zip` required by the producer's verification step. Restore and save use separate entry points of [actions/cache v6.1.0](https://github.com/actions/cache/tree/55cc8345863c7cc4c66a329aec7e433d2d1c52a9), with no prefix fallback or unconditional post-job save.
- Evaluate the workflow's key-generation Python on byte-compared input copies. Repeated inventory reads agree. An edit to application `TranslationPreparation.kt` does not change the digest; changing each existing native inventory member individually does. The trace gives the digest of **local checkout bytes**, not a measured Linux job key.
- Run the unmodified `--verify-only` CLI on an incomplete receipt in the disposable copy. It must reject the receipt. The workflow orders this mandatory step before save and before consumers; a hit does not enter cold preparation. This is rejection evidence, not a successful restore.
- Run the workflow's case-sensitive ref comparison: with default branch `trunk`, a push miss on `refs/heads/trunk` qualifies, but `refs/heads/TRUNK` does not. Only a verified miss on the exact default-branch push can save. Feature pushes, tags, PRs, manual dispatches and existing exact hits are ineligible. `contents: read` and ordinary `pull_request` remain unchanged. These are local policy checks, not a hosted isolation experiment.

The Backlog-3 inventory digest was `89e8c2a6ccbdf85523341b9d1aea7f3c4f5229ba4ac52a99ccd4149ee8f42d4c` after restoring the seven Mozilla patch files to HEAD LF bytes. The preceding Windows CRLF digest was `871b1f622fc26d706e7343e57a6053cb0917428ac2da4a3d81a77d2e0965defa`; that transcript remains at `.cache/backlog3-protected/task2/before-lf-inventory/local-check.txt` (SHA-256 `31c024a3d37133d4b9e4d271e969b7adc129177a841edb480a2ff35192647232`). Neither digest describes the integrated symbol-aware producer or a hosted run.

## Missing hosted evidence

Use an authorized trusted default-branch cold run and a second exact-hit run for the same inputs. Keep job links/attempts, runner identity, resolved key and matched key, SHA-256 values for all four cached files, successful verification and downstream consumer results. Record separate step durations for restore, cold preparation, verification and save (including action-reported transfer sizes), plus end-to-end job duration. Mark skipped steps as skipped, not as measured zero. Compare the hit cost **including transfer and verification** with the cold path; do not substitute local hash or copy timings. Until those records exist, A2/V2 stays open.
