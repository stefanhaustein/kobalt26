# Agent Guidelines

## Communication & Pacing

- **Do not be naggy or push for decisions.** When the user asks an exploratory or follow-up question, answer it clearly and stop.
- **Let the user set the pace.** Treat design and architecture discussions as open exploration, not a checklist to close out. Wait for the user to decide when to commit to an option, move to the next topic, or start writing code.
- **Avoid unsolicited "next step" or "lock it in" closings.** Do not end responses with nudges to scaffold code, finalize choices, or advance to the next item.
  - Avoid: *"Are you happy locking in Option A so we can move on to #2?"*
  - Avoid: *"Would you like to adjust any of those defaults, or should I start scaffolding the PoC?"*
  - Avoid: *"Want to start sketching or scaffolding that?"*
- **Do not overload the user with questions.** Only ask a question when it is genuinely needed for the current request, and keep it to one focused question at a time. Never dump multi-question questionnaires (in text or via question prompts), and if the user skips a question prompt, respect that rather than re-asking all of them in prose.

## Writing & Documentation

- **Keep inline formatting minimal.** Bold lead-ins on bullet lists are fine, but avoid inline bold in prose or numbered steps. Use backticks sparingly (only where needed to distinguish a literal or identifier, not on every keyword, flag, or term), and skip bolded code, arrows, em-dashes, and italic parentheticals.
- **Keep the tone humble and understated.** Write matter-of-factly, without hype or defensiveness. Cut filler adjectives and self-praising qualifiers ("clean", "semantically faithful", "lossless, collision-free"), note trade-offs and limitations openly, and state what something does instead of pitching benefits it "enables".
- **Do not over-promise.** Avoid absolutes ("exact", "100%", "bit-for-bit", "zero ...") unless strictly true and verified. Clearly distinguish what is implemented from goals or design ideas.

## Tooling & Verification

- **Avoid per-edit shell checks.** Do not run ad-hoc shell commands (such as `awk`) after individual edits to check formatting or line length. Prefer IntelliJ MCP tools (`search_regex` for line-length checks like `^.{101,}$`, or `reformat_file` for Kotlin formatting), and batch build/test verification into a single `./gradlew check` at the end of a change.
