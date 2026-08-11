# Android Paragraph Layout and Presets Design

**Date:** 2026-08-11  
**Scope:** Android reflowable text reader only. Applies to styled EPUB, plain EPUB, and the existing plain-text fallback; no book-specific rules.

## Evidence and root cause

On the connected Android 16 device, the first four paragraphs of the plain-content EPUB 《武炼巅峰》 render at roughly 2, 4, 6, and 8 Chinese-character indents. The active settings are the built-in “舒适” preset: 19sp, 1.7 line spacing, 4dp paragraph spacing, two-character indent, and justification.

All reflowable EPUB files now use `NativeRichText`. `buildRichText` appends one block and immediately attaches `AlignmentSpan` and `LeadingMarginSpan` with `SPAN_PARAGRAPH` while that block ends at the current end of a mutable `SpannableStringBuilder`. Android 36 defines a paragraph endpoint at the buffer end as inclusive. Every later append therefore extends every earlier paragraph span, so the leading margins accumulate. The same mechanism can leak prior paragraph alignment into later blocks. This is shared renderer behavior, not EPUB CSS from either reported book.

## Considered approaches

1. **Build first, style fixed ranges afterward — selected.** Append every block and separator, then attach each block’s paragraph spans to final immutable ranges. This retains Android paragraph semantics, author CSS, images, special font sizes, and the existing spacing model.
2. Change paragraph spans to `SPAN_EXCLUSIVE_EXCLUSIVE`. This is a smaller edit, but it discards Android’s paragraph endpoint contract and is easier to regress when text construction changes.
3. Strip or normalize all EPUB paragraph CSS. This would hide some symptoms but destroy legitimate centered titles, zero-indent quotations, signatures, and precision typography; it also would not address the mutable-span root cause.

## Required behavior

- Each paragraph receives exactly one indent and alignment span; no span may extend into a following paragraph.
- Ordinary left/justified text without an author indent uses the reader setting, which defaults to two characters.
- Explicit author `text-indent`, including `0`, wins. Centered/right-aligned blocks, titles, and image-only blocks remain unindented.
- Author alignment, font-size, line-height, and collapsed block margins remain supported. Paragraph spacing is applied once at the separator and never multiplied by the number of prior blocks.
- The plain-text fallback keeps the same two-character default without receiving rich paragraph spans.

## Built-in presets

The presets define all spacing fields explicitly so selecting one cannot inherit stale values from another preset.

| Preset | Font | Line height | Paragraph gap | Indent | Alignment | Horizontal margin |
|---|---:|---:|---:|---:|---|---:|
| 舒适 | 19sp | 1.60 | 2dp | 2 chars | justify | 28dp |
| 大字护眼 | 23sp | 1.65 | 3dp | 2 chars | justify | 32dp |
| 紧凑 | 17sp | 1.42 | 0dp | 2 chars | justify | 22dp |

“舒适” and “紧凑” use zero letter spacing; “大字护眼” keeps `0.01em`. All use normal word spacing. Existing font choices and animation settings remain user-owned. E-INK continues to force white background and no animation.

## Verification

- A host unit regression fixes the final non-overlapping block ranges, including title prefixes and newline separators.
- App unit tests fix all three preset values and prove prior custom spacing cannot leak into a selected built-in preset.
- Run all Android unit tests, lint, and `assembleDebug` with JBR 21 and one Gradle worker.
- Install with `adb install -r`. Recheck the same 《武炼巅峰》 page and the reported styled 《诡秘之主》 chapter: ordinary paragraphs must all start at the same two-character position; headings and explicit zero-indents must remain unindented; page spacing must be stable and readable.

