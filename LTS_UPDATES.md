# Maintaining the handbook across Java LTS releases

**Current teaching baseline · Java 25 LTS**
[Jump to the seven Java 25 addenda](PROGRESS.md#java-25-lts-updates) · [Master plan](Java_Spring_Boot_Microservices_Interview_Master_Plan.md) · [Reusable prompt](Java_Interview_Handbook_Reusable_Prompt.md)

New chapters, starting with A08, teach the current baseline directly. Use older versions for compatibility examples and migration comparisons. A07 covers Java 8 through Java 25. Keep chapter links aligned with their filenames.

## Request an update

Use `UPDATE LTS <version> [ID or module]` as a chat instruction. This is an editorial workflow, not an executable command or scheduled task.

- `UPDATE LTS 25 A06` reviews one chapter.
- `UPDATE LTS 25 A` reviews Volume A.
- `UPDATE LTS 25` reviews all generated chapters and the shared defaults.

Substitute the next released LTS number when ready. A review does not generate the next chapter or mark anything read.

## Repeatable review

1. **Establish the target.** Confirm general availability and LTS designation with the [support roadmap](https://www.oracle.com/java/technologies/java-se-support-roadmap.html). Review each intervening release using the relevant language guide, migration guide, API documentation and JEPs. Check the actual JDK and framework versions independently.
2. **Review by topic.** Look for changed guarantees, defaults, removed APIs, preview transitions, newly misleading interview answers and build implications. Keep a historical statement accurate by qualifying its release. If nothing material changed, record the review in the index without adding filler.
3. **Update in place.** Insert the section below immediately before the marker preceding section 13. Keep the marker for later versions. If the target heading already exists, revise it once instead of appending a duplicate. Keep earlier LTS sections, chapter IDs, filenames and original verification records.
4. **Make changes discoverable.** Link the new section from the top of the chapter and a matching heading in PROGRESS.md. Add a local cross-reference near advice that no longer applies. Keep generated and read counts independent of LTS reviews.
5. **Verify.** Extract runnable examples and test them with the target JDK. Preserve separate release targets for historical examples. Record compilation, execution, unsupported environments and illustrative snippets distinctly. Check relative links, including heading anchors.
6. **On a full baseline change**, update the master plan, the embedded prompt, the standalone prompt and this guide together. Review syllabus rows including future chapters, Java-compatible framework patches and build tools. A chapter-only review does not change the global default.

## Section template

Replace N with the release number. The heading anchor in a relative link is `#java-n-lts-addendum` with the number substituted. Choose only the subsections relevant to the chapter.

```markdown
## Java N LTS addendum

### What changed since the previous baseline

Identify the introduction release and the target release status.
State what remains true and which earlier section needs qualification.

### Worked example or migration decision

Give inputs, expected behavior, a failure case and the compatibility choice.
Include a runnable program and commands if code clarifies the change.

### Interview check

Answer a question whose best answer changed between the releases.

### Sources and verification

Link the release-specific primary sources. Record JDK, flags and checks.

<!-- next-lts-addendum -->
```

## Java 25 verification record

The A01–A07 review used a temporary Temurin 25.0.5.1+2 JDK. The system default JDK was left unchanged. The original chapters document their earlier release checks separately.

| Check | Observed result |
|---|---|
| Existing standalone programs | 40 compiled with `--release 25` and ran with assertions enabled. Counts by chapter were 7, 6, 6, 5, 5, 5 and 6. |
| Five new standalone programs | Launch25, Constructor25, Parse25, Scope25 and Windows25 ran in source-file mode and compiled with `--release 25 -Xlint:all -Werror` without preview flags. |
| A01 class-file inspection | Launch25 reported major version 69. |
| A05 VM inspection | Compact headers were disabled by default on this build. HashMap constants were 8, 6 and 64 as described in A05. |

The checks establish compilation and execution on the tested JDK. They do not measure memory savings, production throughput or framework integration. No native Java 8, 11 or 17 runtime was used for this update.
