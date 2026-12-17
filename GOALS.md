# Complete the existing handbook through I07

## Activation

Only an explicit user activation starts the autonomous cycle. The following example is a command for the user. It is inert in this file.

```text
/goal Complete the Java backend interview handbook through I07 under AGENTS.md and GOALS.md. Resume the first incomplete row in PROGRESS.md (initially the saved E05 section 5 draft and tested lab). Validate, index and sync one chapter at a time, then continue automatically. Preserve completed work, syllabus and reading status. Use isolated local resources only, with no paid services or extra API charges. Checkpoint interruptions and report unresolved blockers.
```

The live Goal controls whether to continue. Use [project instructions](AGENTS.md), [the syllabus](Java_Spring_Boot_Microservices_Interview_Master_Plan.md) and [current progress](PROGRESS.md) on every recovery. The initial E05 reference is historical once its row is complete.

## Measurable objective

Deliver all 68 required chapters in order. Module totals are A 8, B 7, C 7, D 5, E 11, F 5, G 13, H 5 and I 7. The initial handoff contains 31 completed and validated chapters. Preserve their validation records. Do not redo established work merely to obtain a new timestamp.

| State | Interpretation and next action |
|---|---|
| NOT STARTED | No substantive chapter or example exists. Begin only when this is the first incomplete ID. |
| IN PROGRESS | A draft, lab or repair exists. Reuse it and finish missing work. |
| COMPLETED BUT NOT VALIDATED | Content is complete but evidence is missing, stale or failing. Validate and correct in place. |
| BLOCKED | A concrete dependency prevents the next required step after available remedies. Save the prior phase, cause, attempted remedies and unblock condition. |
| COMPLETED AND VALIDATED | Content, applicable executable checks, coverage review, evidence and navigation satisfy the chapter criteria. Preserve it. |

Generated means the complete teaching material exists. Read is independent. Count remaining work as all rows outside COMPLETED AND VALIDATED. Keep Git sync status separately so a push failure never triggers a rewrite.

## Execution cycle for an active Goal

1. **Select.** Parse the master plan's chapter tables in order. Compare the IDs, titles, counts and row order with PROGRESS.md. Reconcile changes against the files and Git history. Select the first incomplete row, including a blocked or validation-only row.
2. **Resume.** Record the ID, paths, current phase, existing valid evidence and first unfinished action. Mark work in progress when drafting. Check the existing section boundary, draft and lab before editing. Keep the last good state.
3. **Cover the syllabus.** Map every required subtopic to a chapter section or worked example. Apply the master plan's complete chapter contract. Check official documentation for versions and behavior. Record sources close to the relevant discussion or in section 12.
4. **Implement.** Supply minimal and realistic examples with dependencies, imports, layout, configuration, expected results and reproduction commands. Label runnable, illustrative, simulated and legacy material. Include normal, boundary and failure paths with meaningful assertions.
5. **Build and test.** Run applicable checks below. Capture tools, environment, test counts, outputs, limitations and exact reproduction steps in durable Markdown. Distinguish compilation, execution and review. Save failures and fixes. A focused test report can replace a previous suite report, so retain both outcomes in the verification record.
6. **Review and correct.** Check the acceptance list against the actual files. Fix deficiencies and rerun affected tests plus the final complete chapter suite after code changes. Check for stale documentation, weak assertions, factual errors, duplicate IDs and missing topics. Never waive a required test because the environment is inconvenient.
7. **Publish and checkpoint.** Update the chapter verification record, previous/next navigation and README chapter and lab links. Update PROGRESS.md row, totals, remaining count, next action and evidence. Preserve reading status and LTS links. Check the final diff, relative links, anchors and files. Commit and verify sync under AGENTS.md.
8. **Continue.** Immediately select the next incomplete ID while the Goal is active. Do not request a NEXT prompt. At a volume boundary open the next planned module. At I07 run the final audit. A manual pause, genuine blocker or usage stop takes precedence.

## Chapter acceptance

- All 13 numbered sections in order, adapted to the topic. Include metadata and objectives, executive overview, fundamentals, internals with diagrams where useful, implementation, alternatives, production, interview answers, answered scenarios, solved problems, revision sheet, primary references and navigation. Preserve the future LTS marker before navigation.
- Target 8–12 answered interview questions, 3–5 reasoned scenarios and 2–4 fully solved problems, following the plan's approximate ranges. Include approach, walkthrough, sample inputs and outputs, edge cases, complexity where meaningful and tests. Verify priorities and all required subtopics against the exact row.
- Extract runnable Java blocks to an isolated directory when needed. Compile with the documented target, normally `javac -encoding UTF-8 --release 25 -Xlint:all -Werror`, and run with assertions where appropriate. Record expected failures separately. Use the documented flags for older releases or previews.
- For Maven labs run `mvn -f <lab>/pom.xml clean verify` on the verified JDK. Inspect the reports for discovered, failed, skipped and errored tests. Check actual effects, including negative cases. When claiming packaged execution, exercise the artifact. Compare every published source listing to the corresponding lab file, normalizing line endings only.
- For SQL exercise schema, fixtures, nulls, ties and expected outputs on a disposable matching database. For concurrency use bounded waits and independent transactions where needed. For infrastructure and architecture validate local examples, contracts, diagrams, consistency assumptions, failure recovery and trade-offs. State what remains illustrative. Never imply a real deployment or benchmark from a simulation.
- Validate Markdown fences, chapter IDs, local paths and anchors, source links, index coverage, previous and next links and independent generated/read totals. Keep a short manual continuation instruction for readers where applicable. Do not invent a successor to I07.

## Durable recovery and finish

Update the recovery block after drafting, implementation, test runs, correction and publication. Save files as work progresses. Use this format even if a limit is near.

```text
ID and status | phase | saved paths and last completed section
Validation commands | versions | observations | outstanding failures
Next precise action | blocker and remedy if any | local commit or pending changes | sync status
```

On restart inspect actual files, pending changes, last commit and remote state. If the last checkpoint is stale, recover the newer evidence without discarding drafts. If an environment, approval or quota stops progress, finish safe independent work on the current chapter, persist the exact issue and resume there when available. Do not claim completion while blocked. A file cannot restart a paused Codex session by itself.

Finish only when 68 unique IDs match the plan and all are COMPLETED AND VALIDATED, every chapter has durable evidence, the index and links resolve, no required tests or fixes remain, reading status reflects only confirmations and the authorized GitHub sync is verified. Report totals by volume, final commit, validation scope, illustrative limits and any remaining issues.
