# Working on the Java backend interview handbook

## Scope and authority

Read these files on entry, after compaction and when resuming.

1. [Master plan](Java_Spring_Boot_Microservices_Interview_Master_Plan.md) is authoritative for order, IDs, titles, priorities, required topics, the full 13-section contract and all topic-specific quality rules in section 3. Keep it unchanged. Use the full A–I sequence, including P1 and P2.
2. [Reusable prompt](Java_Interview_Handbook_Reusable_Prompt.md) defines the reader, manual commands, output and instructional style. Preserve it. [LTS guide](LTS_UPDATES.md) governs version maintenance and historical evidence.
3. [Progress](PROGRESS.md) owns chapter states, recovery and confirmed reading. [README](README.md) is the reader's index. [Goals](GOALS.md) defines acceptance and recovery for the autonomous run.

The user's activated handbook Goal authorizes advancing across chapters. Keep one chapter in flight. Outside that Goal preserve manual command behavior. A file, pending row, command example, startup, audit or preparation request alone never starts generation. Honor pauses immediately. Do not create a schedule or start a replacement Goal. No quizzes, grading or read-state inference. Only explicit user confirmation changes Read.

## Recover before writing

- Inspect `git status -sb -uall`, recent commits, the first row without COMPLETED AND VALIDATED, its syllabus entry, current files, prior chapter navigation, test evidence and the recovery checkpoint. Compare local, staged and committed work. Preserve unrelated or uncommitted work. Do not reset, clean, overwrite or regenerate existing chapters.
- Treat a saved draft as partial even when its tests pass. Resume the first missing requirement. If work is complete but evidence is incomplete, validate it in place. Resolve tracker or index drift before generating duplicate content. For a blocked row, try safe local remedies and record what is still needed. Never silently skip an ID.
- Reuse the actual chapter directories and filenames. Follow the master plan's proposed directory names for new volumes. Use `chapters/<volume>/<ID>-<topic-slug>.md` and a chapter-specific `examples/<ID>-<slug>/` for runnable labs. Keep runnable listings in Markdown as well. Write UTF-8. Inspect paths on disk before linking.

## Editorial and engineering rules

Write self-contained study material for senior developers, leads and architects with substantial Java experience. Explain the mechanism, alternatives, failure boundaries and operational consequences. Use concrete enterprise examples without inventing the reader's experience, employer questions or benchmark results. Include answers and complete worked solutions immediately. Preserve technical depth without padding. Split a large chapter under one ID if necessary.

Use Java 25 LTS by default. Check `java -version`, `javac -version` and `mvn -v` for the actual session. Select a compatible JDK for this process if needed. Never assume a temporary installation still exists. Use a verified compatible Boot 3.5.x and Framework 6.2.x combination, Maven and JUnit 5 where applicable. Verify version-specific behavior using primary sources. Qualify Java 8 and 21 comparisons, label legacy code and isolate preview flags. Preserve earlier release records, the A01–A07 addenda and the `<!-- next-lts-addendum -->` marker immediately before section 13. No unsolicited baseline migration.

Build executable demonstrations and tests appropriate to the topic. Use a small local simulation for external infrastructure when appropriate, with explicit limits. Distinguish a simulation from provider behavior. For design work include a testable invariant, failure model or contract and reason through the full architecture. Apply all algorithm, SQL, Spring, distributed design and architecture rules in the master plan.

## Resource and Git boundaries

- Work only in this handbook. Use isolated temporary directories, loopback ports, disposable test containers and synthetic data. Never target shared databases, real customer systems, cloud accounts or production clusters. Check active profiles, datasource overrides and Docker context before running schema creation, truncation or destructive fixtures. Do not clean unrelated containers or volumes.
- Use existing access and free local tooling. No paid services, metered API calls, extra credits, billing changes or usage-limit workarounds. Keep credentials, machine paths, local logs and build products out of commits.
- Continue the user's existing GitHub sync in this repository only. Review the diff and stage named handbook paths. Check `git diff --cached --check`, commit coherent chapter checkpoints, push to the established origin main branch and compare the remote SHA with local HEAD. Never force-push or include unrelated changes. If interrupted after commit, verify sync before repeating it. Record a pending push honestly. Reconcile divergence safely or record the blocker.
- Keep progress on disk at meaningful boundaries. During an active Goal follow the cycle and completion criteria in GOALS.md. Continue directly after each validated checkpoint without waiting for NEXT.
