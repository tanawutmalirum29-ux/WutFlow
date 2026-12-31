# WB roadmap — evidence gates

Phase 0/1 are the first implementation, with later work separated into linked issues. The phase gate is acceptance, not merely source files or CI.

| Phase | Issue | Deliverable and prerequisite |
|---|---|---|
| 0 | #162 | Audit/contracts/module boundary/test plan |
| 1 | #163 | Real read-only shared capture, manual calibration/preview, stable/fresh guards; device gate |
| 2 | #164 | Actual game shape discovery, board/tray parsing, independent evidence/registry, optional imports |
| 3 | #165 | Isolated Cloudflare backend + offline sync, verified quotas, device auth, no paid resources absent approval |
| 4 | #166 | GPT optional/manual/local reviewer, deterministic validation and budget |
| 5 | #167 | Actual transitions, verified rules; no inferred scoring/refill/game-over |
| 6 | #168 | Reference matrix and bitboard validated on real transitions; verified-only shape environments |
| 7 | #169 | Baseline legal multi-piece search, survival first, hard cases and time budget |
| 8 | #170 | Live controller only after same-device capture/rules/geometry/dispatch validation |
| 9 | #171 | Real-vs-sim experience, immutable dataset and distributions |
| 10 | #172 | Future planning from observed distributions only |
| 11 | #173 | Heuristics then self-play/search learning/RL conditional on validated simulator |
| 12 | #174 | Champion/challenger, signed compatible OTA updates + rollback |
| 13 | #175 | Research dashboard with actual denominators and evidence |
| 14 | #176 | Visualize real search traces, full QA and production acceptance |

Version WB 0.1 is foundation; 0.2 discovery; 0.3 cloud; 0.4 review/rules; 0.5 simulation; 0.6 solver; 0.7 controlled gameplay; 0.8 learning; 0.9 future planning; 1.0 production only when gates pass. Independent pieces may develop in parallel but never activate unverified control/training in production.
