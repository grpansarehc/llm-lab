# Topic 1 - LLM fundamentals: notes

Fill this in after running `mvn -q compile exec:java`. It is your Atlas evidence, so write it in your own words.

## What is a token? (exp 1, 7)
- Exp 1: a one-sentence question = 22 input tokens. The answer used 376 output tokens, but only ~230
  were visible text; the rest was hidden thinking (Opus 5.5 always reasons a little), billed as output.
- Output was 99% of the cost ($0.0075 of $0.0076): output tokens are 5x the price of input
  ($20 vs $4 per 1M). Shorter answers save more than shorter prompts.
- The response `content` is a list of blocks (`thinking`, `text`, later `tool_use`), plus
  `stop_reason` and `usage`. The app reads only the `text` blocks.
- Exp 7 (countTokens, free - no model call):

  | text | chars | tokens |
  |---|---|---|
  | "Hello" | 5 | 11 |
  | "Hello " x100 | 600 | 308 |
  | "नमस्ते, आप कैसे हैं?" | 20 | 25 |

- ~10 tokens are fixed per-request overhead (message wrapper): "Hello" itself is ~1 token.
- Without overhead: Hindi ~15 tokens for 20 chars (~0.75/char). A similar English sentence
  ("Hello, how are you?") is ~6 tokens for 19 chars (~0.3/char). Hindi costs ~2.5x more for the
  same meaning, because the tokenizer saw far less Hindi in training.
- Repetition doesn't compress: 100x "Hello " is ~300 tokens, billed in full.

## System prompts (exp 2)
- Same question ("What is a context window?"), 3 system prompts:

  | System prompt | out tokens | cost |
  |---|---|---|
  | helpful assistant | 575 | $0.0116 |
  | 10-year-old, max 2 sentences | 115 | $0.0025 |
  | senior ML engineer, tradeoffs | 1000 (cut off) | $0.0202 |

- Input barely changed (25 -> 42 tokens) but output varied 8x. The system prompt controls tone,
  depth, length - and therefore cost. The model obeyed the 2-sentence limit exactly.
- The "senior engineer" answer hit max_tokens=1000 and stopped mid-sentence.

## Statelessness & context window (exp 3)
- Input tokens per turn: 23 -> 287 -> 333, even though my questions were tiny ("And my name?").
- The model has no memory: it answered "Sam" / "ITSM" only because the app resent the whole
  history (`addUserMessage` / `addAssistantMessage`) in every request.
- Every old reply is billed again as input on every later turn, so long chats need trimming or
  summarising. Only visible text is resent, not the hidden thinking.
- Link to RAG: the model only knows what is in the request, so to answer about company data you
  must put that data in the request.

## stop_reason (exp 4)
- Asked for "10 uses of LLMs in ITSM" with max_tokens=30. Got only `# 10 U` and
  `stop_reason: max_tokens` (in=25, out=30, $0.0007).
- All 30 tokens were used, but only ~4 were visible: hidden thinking counts toward max_tokens
  too. Set the limit too low and the model can spend it all on thinking before answering.
- App handling: always check stop_reason. On `max_tokens`, don't treat the text as complete
  (e.g. broken JSON). Raise the limit, ask it to continue, or show an error.

## Effort / thinking (exp 5)
- Puzzle: 8 business-hour SLA, ticket opened Friday 3:30pm. Correct answer: Monday 3:30pm.

  | effort | correct? | out tokens | time | cost |
  |---|---|---|---|---|
  | low | yes | 200 | 6641 ms | $0.0042 |
  | high | yes | 208 | 2514 ms | $0.0044 |

- Both got it right, both mentioned the Monday-holiday edge case. Almost no token difference:
  effort is a ceiling, not a fixed amount - the model only thinks as much as the problem needs,
  and this puzzle was easy for it.
- Low was *slower* only because it ran first (connection/TLS warm-up). Single timings are noisy;
  measure several runs before concluding anything about latency.
- Takeaway: use low effort for simple tasks; save high for genuinely hard multi-step problems,
  and test on your own tasks rather than assuming.

## Streaming (exp 6)
- Asked for a 5-haiku sequence about on-call nights. First token 11337 ms, total 12602 ms.
- ~11.3 s of silence = the model's hidden thinking happening first (my code only prints text
  deltas). Then the whole visible poem streamed out in ~1.3 s.
- Lesson: with a thinking model, time-to-first-token is dominated by thinking, not by writing.
  A chat UI should show a "thinking…" indicator during that gap; lower effort shortens it.
- Streaming doesn't make the total faster; it makes the answer *appear* sooner once writing starts.
- My streaming code doesn't print usage/cost (it would need the final message_delta event).

## Why LLMs hallucinate (read + summarise in 3-4 lines)
- An LLM predicts the most *likely* next token, not the most *true* one. It has no fact database
  and no built-in "I don't know" signal, so a fluent, confident guess looks the same as a fact.
- Training rewards plausible text; when knowledge is missing, outdated (training cutoff) or never
  seen (our company's SLA policy, holiday calendar - see exp 5), it fills the gap with something
  that sounds right.
- Fixes in later topics: clear prompts that allow "I don't know" (2), tools for real data (3),
  RAG with citations (4), and evals to measure the error rate (5).

## Cost of running this topic
- Exp 1: $0.0076 · Exp 2: $0.0342 · Exp 3: $0.0107 · Exp 4: $0.0007 · Exp 5: $0.0086 · Exp 6: ~$0.01 · Exp 7: $0 (countTokens is free)
- Total: ~$0.07 for the whole topic

## Side note
- Windows console garbled ¾ ≈ – ² until UTF-8 output was enabled (`.mvn/jvm.config` + `chcp 65001`).
