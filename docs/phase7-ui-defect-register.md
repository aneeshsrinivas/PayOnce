# PayOnce Phase 7 UI Defect Register

| ID | Route | Severity | Root Cause | Fix | Retest |
|---|---|---|---|---|---|
| DEF-UI-001 | `/` | MEDIUM | `.badge-warning` used `#B7791F` on `#FEF6E7` (3.38:1 contrast < 4.5:1 WCAG AA) | Updated `--status-warning` in `tokens.css` to `#8A5300` | PASS (axe-core 0 critical/serious) |
| DEF-UI-002 | `/dashboard/*` | INFO | Full-page `page.goto()` clears in-memory `accessToken` by design | Verified SPA sidebar navigation preserves in-memory session | PASS |
