# Topic 6 - Capstone: "Ask AI" over meeting transcripts

Run (PowerShell needs both -D args quoted): `mvn -q compile exec:java "-Dtopic=lab.t6.AskAi" "-Dexec.args=N"` (N = 1-2).
Code: `src/main/java/lab/t6/AskAi.java`. Model: `claude-opus-5-5` ($4 in / $20 out per 1M tokens).
Outputs below are copied exactly from the console (2026-12-03).

**Scope note:** the plan was to build "Ask AI" in the Phase 2 project (transcribe-backend). No open
issue covers that work, and team rules forbid code without an assigned issue, so the capstone is a
standalone version in this repo. It is the same feature: questions answered from meeting
transcripts, with citations. The finding in "What this means for Phase 2" below points at the real
remaining work.

## What it combines

| Topic | Used here |
|---|---|
| 2 Prompting | One system prompt: use only the given turns, cite every fact, fixed refusal sentence |
| 3 Tool use | Agent loop with 2 tools: `search_transcripts(query)` and `list_meetings(customer)` |
| 4 RAG | Each speaker turn is a chunk with the id `<meeting-id>#<turn>`; TF-IDF retrieval with min score |
| 5 Evals | 16 cases, code graders (valid citations, correct refusal) + reference-based LLM judge |

**Data:** 4 fake sales-call transcripts (Acme discovery and demo, Globex renewal, Initech intro),
29 turns. Each chunk is prefixed with the meeting title and date, so a search for "Acme" also
finds the Acme turns.

**Two versions of the system:**
- **A. Fixed pipeline:** retrieve the top 4 turns for the raw question, then 1 answer call.
- **B. Agent:** the model picks its own search words, can search several times and list meetings,
  then answers. Max 6 calls.

System prompt (both):
```
You answer questions about our sales meetings. Use only the transcript turns you are given.
Cite every fact with the turn id in square brackets, like [acme-2026-11-03#4].
If the transcripts do not contain the answer, say "I can't find that in the meetings." Do not guess.
Answer in at most 4 short sentences or a short list.
```
The agent also gets: `Use the tools to find turns before answering. Today is 2026-12-03.`

---

## Experiment 1 - Demo: pipeline vs agent

```
Q: List every action item Priya owns.
  [pipeline] retrieved [initech-2026-11-25#6, acme-2026-11-20#6, acme-2026-11-03#7, globex-2026-11-12#6] | calls=1 cost=$0.00508
  answer: Priya owns three action items:
          - **Acme:** Send the SSO setup guide by Friday [acme-2026-11-03#7].
          - **Acme:** Send a revised quote for 40 seats by 25 November [acme-2026-11-20#6].
          - **Initech:** Follow up in the second week of January [initech-2026-11-25#6].
  [agent] search_transcripts("Priya will") -> [initech-2026-11-25#1, acme-2026-11-03#3, acme-2026-11-20#1, acme-2026-11-20#4]
  [agent] search_transcripts("Priya action item") -> [initech-2026-11-25#6, acme-2026-11-20#6, acme-2026-11-03#7, globex-2026-11-12#6]
  [agent] search_transcripts("Priya send follow up") -> [initech-2026-11-25#6, acme-2026-11-03#7, acme-2026-11-03#5, globex-2026-11-12#2]
  [agent] search_transcripts("Priya can you") -> [acme-2026-11-03#1, initech-2026-11-25#1, acme-2026-11-03#3, acme-2026-11-20#1]
  [agent] list_meetings("all")
  [agent] calls=3 tools=5 cost=$0.02803
  answer: Priya took three action items in the meetings:
          - **Acme Corp:** Send the SSO setup guide by Friday [acme-2026-11-03#7].
          - **Acme Corp:** Send a revised quote for 40 seats by 25 November [acme-2026-11-20#6].
          - **Initech:** Follow up in the second week of January [initech-2026-11-25#6].
          The two Acme due dates have passed, and the meetings don't say whether she finished either one. The one Globex action item belongs to Arjun, not Priya [globex-2026-11-12#6].

Q: Who complained about reports being too slow?
  [pipeline] retrieved [acme-2026-11-03#4, globex-2026-11-12#3] | calls=1 cost=$0.00418
  answer: **Kim at Globex** raised a report performance issue during the renewal check-in: the weekly report export times out for date ranges longer than 90 days [globex-2026-11-12#3]. Kim described it as a timeout, not as reports being slow in general.
  [agent] search_transcripts("reports too slow") -> [globex-2026-11-12#3]
  [agent] search_transcripts("reporting slow load time") -> [globex-2026-11-12#3]
  [agent] search_transcripts("dashboard performance takes forever") -> []
  [agent] calls=3 tools=3 cost=$0.01814
  answer: Nobody in the meetings says reports are "too slow." The closest complaint is from Kim at the Globex renewal check-in on 2026-11-12, who said the weekly report export times out for date ranges longer than 90 days [globex-2026-11-12#3]. ...
```

### What it shows
- Both versions gave the right answers, but the agent cost 4-5x more ($0.028 vs $0.005).
- The agent searched in parallel with different wordings, used the date to note that the Acme
  deadlines have passed, and pointed out that the Globex item belongs to Arjun. That is more
  thorough, but nobody asked for it.
- On the second question it kept searching after it already had the answer, to make sure it
  hadn't missed anything.

---

## Experiment 2 - Eval: fixed pipeline vs agent (16 cases)

Cases: 11 single facts (01-11), 3 that need several turns or meetings (07, 08, 12), 2 paraphrases
(13, 14), and 2 not in the transcripts (15 "discount we offered", 16 "Globex contract value").
A case passes if the judge says PASS and the citations are valid; cases 15-16 pass on correct refusal.

### A. Fixed pipeline
```
  SCORE 13/16 pass | API calls 16 (1.0 per question) | tool calls 0 | cost=$0.1203
```
Failures:
```
  06  ok    XX    FAIL    1     0    FAIL - Answer misses the Freshdesk 28 lakh quote and claims it can't be found.
        answer: I can't find that in the meetings. The only quote mentioned is our own: Priya is sending Acme a revised quote for 40 seats by 25 November [acme-2026-11-20#6].
  08  ok    ok    FAIL    1     0    FAIL - Omits the timeout on ranges over 90 days and doubts the fix targets the export.
        answer: Globex wants the export fixed before renewing; if it is, they plan to renew for 3 years [globex-2026-11-12#5]. Arjun called "a known bug" with a fix scheduled for the 2 December release [globex-2026-11-12#4]. Turn #3 is missing, so I can't confirm that bug is the export problem, though it seems likely.
  11  ok    XX    FAIL    1     0    FAIL - Answer claims no requirements found; omits asset tracking for 60 laptops.
        answer: I can't find that in the meetings. The Initech intro call only notes that they are a 12-person startup with no dedicated IT team [initech-2026-11-25#2]; it doesn't state any requirements.
```

### B. Agent
```
  SCORE 14/16 pass | API calls 45 (2.8 per question) | tool calls 49 | cost=$0.3620
```
Failures:
```
  06  ok    XX    FAIL    3     4    FAIL - Answer says no competitor quote exists; omits Freshdesk's 28 lakh quote.
        answer: I can't find that in the meetings. None of the Acme meetings mention a competitor's quote. The only pricing discussed is our own: ...
  07  ok    ok    FAIL    3     3    FAIL - Omits the Freshdesk competing quote of 28 lakh.
        answer: The main risk is that the price is over Acme's budget: - **Price vs. budget:** The quote came in at 34 lakh rupees, but Acme's approved budget is 30 lakh rupees per year [acme-2026-11-03#5]. ...
```

### Comparison
| Version | Pass | API calls / question | Cost for 16 | Cost per correct answer |
|---|---|---|---|---|
| A. Fixed pipeline | 13/16 | 1.0 | $0.1203 | $0.0093 |
| B. Agent | 14/16 | 2.8 | $0.3620 | $0.0259 |

### What it shows
- **The agent fixed the pipeline's retrieval misses.** Cases 08 and 11 failed in the pipeline
  because one search on the raw question missed a turn. Turn #3 was missing in case 08, and the
  model even said so. The agent searched again with other words and found it.
- **Both failed on the same root cause: keyword search.** "What did the competitor quote?" never
  matches "Freshdesk quoted us 28 lakh", because no word overlaps. The agent searched 4 times and
  still could not find it, because it cannot guess the name "Freshdesk". Only meaning-based
  (embedding) search fixes this. This is the topic 4 synonym miss again, at the scale of a real
  feature.
- **The refusals worked.** Both versions refused cases 15 and 16 (discount, contract value)
  without inventing numbers. In the cases that failed with a refusal, the refusal was honest given
  what retrieval returned.
- **The agent costs 3x more for +1 case.** It is worth it when questions need several searches.
  A fixed pipeline with better retrieval may be the cheaper route to the same score.
- Case 07 was a partial answer (it missed one of four reference facts), which the judge rightly
  failed.

---

## What this means for Phase 2 (transcribe-backend "Ask AI")
1. **Semantic search is the gap that matters.** Keyword retrieval caps quality, even with an
   agent. This matches the Phase 2 goal's remaining item: "embedding generation exists, but search
   is still keyword-based". Switching retrieval to vectors (with keyword search as a fallback:
   hybrid search) would fix case 06.
2. **Keep the citation and refusal rules.** Turn-level ids made every answer checkable, and the
   refusal rule stopped invented numbers.
3. **Build the eval before the change.** These 16 cases (and the graders) can be pointed at the
   real endpoint to measure the switch to embeddings, instead of judging it by eye.
4. **Agent or pipeline?** Use the agent for list and summary questions across meetings, and the
   pipeline for single facts. Or start with the pipeline and let the agent search again only on a
   refusal.

## Key takeaways (capstone)
1. A real "Ask AI" feature uses all of the earlier topics together: prompt rules, tools, retrieval,
   citations and an eval.
2. Retrieval quality sets the ceiling. Prompting and agents can work around misses, but only
   better search removes them.
3. Agents search more thoroughly but cost about 3x. Measure whether that buys enough accuracy.
4. Without the eval, both versions "looked right" in the demo. The eval found the competitor-quote
   blind spot and the real cost of the agent.

## Cost of running this topic
- Exp 1 demo: ~$0.056 · Exp 2 pipeline eval: $0.1203 · Exp 2 agent eval: $0.3620
- Total: ~$0.54
