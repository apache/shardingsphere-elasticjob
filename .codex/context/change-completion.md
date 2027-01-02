<!--
  Licensed to the Apache Software Foundation (ASF) under one or more
  contributor license agreements.  See the NOTICE file distributed with
  this work for additional information regarding copyright ownership.
  The ASF licenses this file to You under the Apache License, Version 2.0
  (the "License"); you may not use this file except in compliance with
  the License.  You may obtain a copy of the License at

      http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
-->

# Change Completion Loop

This file is the sole owner of completion-loop orchestration. Other policy sources may route here or define their own implementation and verification rules, but must not duplicate this sequence or its review selection.

Apply this loop to authorized changes to Git-tracked files and unignored untracked files, including restoration or rollback.
Untracked Git-ignored files and files outside Git repositories are outside this loop's scope.
Deliverables include source, tests, scripts, build files, generated artifacts, configuration, documentation, prompts, Skills, and AGENTS.md.
A read-only review does not enter this loop merely because its input contains changed files.
Private review snapshots, ledgers, logs, and drafts used only to perform the review stay outside the declared candidate and do not recursively trigger review.

1. Confirm the post-write task-delta audit required by `AGENTS.md` is current for the read-only diff, surrounding context, and acceptance checklist.
   Confirm every task-introduced hunk is necessary and allowlisted, prohibited paths have no task delta, architecture changes were authorized, tests protect owned behavior, and unattributed work remains untouched.
2. Apply any missing or invalidated triggered coding-standard and simplification checks to the effective task delta.
   Treat scripts, searches, formatters, compilation, tests, benchmarks, and review tools as evidence rather than proof, and fix every safe in-scope violation.
3. Run the applicable verification and non-regression checks that lack valid current-state evidence.
   An invalidated, unmatched, missing, or inconclusive required result keeps the task incomplete.
4. Self-review the final diff and run the targeted checks for it.
   This is the default review for every change, and an agent without subagents completes the task with it.
   - Use the [review-pr](../skills/review-pr/SKILL.md) Skill in Formal Review Mode only when the user asks for a review.
   - For a change of a public API or SPI, of registry center data or of concurrent behavior, recommend one independent reviewer to the user.
     The blind review by several reviewers is used only when the user asks for it.
   - When the final task delta adds, extends or strengthens defensive code, check that delta against the existing defensive-code rules.
5. Hand off when the required checks pass and no later deliverable-content write or new evidence invalidates them.
6. Fix a safe in-scope finding of the self-review or of a requested review, and rerun only the checks which the fix invalidates.
7. A scope expansion, missing authority, unresolved architecture choice or high-risk action keeps the task incomplete.
   Report the exact decision, authority, unavailable evidence or concrete failure preventing continuation, and yield for user action only when that action is required.
   Do not claim successful completion or provide commit artifacts while the task remains incomplete.
8. After every code-writing task completes, provide a nonempty `Commit Message:` without requiring a separate user request; this never authorizes Git mutation.
   Provide manual Git commands only when the user requests them.
   For requested manual Git commands, propose `git commit --dry-run --only` and `git commit --only` for only task-owned files without unrelated hunks.
   Include `git add -- <new-task-paths>` first only when requested manual instructions need to add untracked task files.
   Never execute a Git write without exact current-task authorization.

Do not repeat a still-valid completed check or audit.

If a report or verdict is disproved, correct it first and identify the evidence that changed the conclusion.
Repair a policy, schema, validator, prompt or regression case only when the task already authorizes that target and evidence proves an independent underlying defect.
Otherwise report the minimum additional scope instead of changing policy to justify the correction.

The final response leads with the outcome and names the changed files, verification status, remaining risks, and the next action only when one is still required.
Put what was checked on a `Verification:` line after code changes; the optional project hook looks for it.
When required user input blocks completion, state it on a `Required User Action:` line and omit commit artifacts.

Any later repository deliverable-content write requires the applicable checks again.
