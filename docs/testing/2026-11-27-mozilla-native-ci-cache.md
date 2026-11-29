# Mozilla native cache: Host checks evidence

**Task 2 status: local contract checked; hosted acceptance (A2/V2) blocked.** No authorized run of this workflow revision is available. No GitHub cache transfer, successful cold build, valid hit, consumer result or speedup is claimed here.

## Local check

From the worktree root: `python .cache/backlog3-protected/task2/check.py`. The one-off probe and `local-check.txt` transcript are retained in that directory with the byte-compared pre-edit workflow (`host-checks.before.yml`, SHA-256 `22b748168ee87110a8f019cd8f2eb800ef4cb1210755d3dc29d373585c94ea1d`). The check uses PyYAML and the existing project producer; it does not build JNI or exercise a third-party library.

- Resolve the YAML restore/save paths and keys. Only the producer-named AAR, receipt and corresponding-source tarball are included. Restore and save use the separate entry points of [actions/cache v6.1.0](https://github.com/actions/cache/tree/55cc8345863c7cc4c66a329aec7e433d2d1c52a9); no prefix fallback or unconditional post-job save.
- Evaluate the workflow's key-generation Python on byte-compared input copies. Repeated inventory reads agree. An edit to application `TranslationPreparation.kt` does not change the digest; changing each existing native inventory member individually does. The trace gives the digest of **local checkout bytes**, not a measured Linux job key.
- Run the unmodified `--verify-only` CLI on an incomplete receipt in the disposable copy. It must reject the receipt. The workflow orders this mandatory step before save and before consumers; a hit does not enter cold preparation. This is rejection evidence, not a successful restore.
- Run the workflow's case-sensitive ref comparison: with default branch `trunk`, a push miss on `refs/heads/trunk` qualifies, but `refs/heads/TRUNK` does not. Only a verified miss on the exact default-branch push can save. Feature pushes, tags, PRs, manual dispatches and existing exact hits are ineligible. `contents: read` and ordinary `pull_request` remain unchanged. These are local policy checks, not a hosted isolation experiment.

The current local inventory digest is `89e8c2a6ccbdf85523341b9d1aea7f3c4f5229ba4ac52a99ccd4149ee8f42d4c` after the seven Mozilla patch files were restored to exact HEAD LF bytes. The earlier Windows CRLF inventory digest was `871b1f622fc26d706e7343e57a6053cb0917428ac2da4a3d81a77d2e0965defa`; its byte-compared transcript remains at `.cache/backlog3-protected/task2/before-lf-inventory/local-check.txt` (SHA-256 `31c024a3d37133d4b9e4d271e969b7adc129177a841edb480a2ff35192647232`). Neither transcript is a hosted cache run.

## Missing hosted evidence

Use an authorized trusted default-branch cold run and a second exact-hit run for the same inputs. Keep job links/attempts, runner identity, resolved key and matched key, all three artifact SHA-256 values, successful verification and downstream consumer results. Record separate step durations for restore, cold preparation, verification and save (including action-reported transfer sizes), plus end-to-end job duration. Mark skipped steps as skipped, not as measured zero. Compare the hit cost **including transfer and verification** with the cold path; do not substitute local hash or copy timings. Until those records exist, A2/V2 stays open.
