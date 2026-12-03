# Topic 5 - Evaluation and reliability (20-case eval, LLM judge): notes

Run (PowerShell needs every -D arg quoted): `mvn -q compile exec:java "-Dtopic=lab.t5.Evals" "-Dexec.args=N"` (N = 1-3).
Code: `src/main/java/lab/t5/Evals.java`. Model: `claude-opus-5-5` ($4 in / $20 out per 1M tokens) for
both the system and the judge. Outputs below are copied exactly from the console (2026-12-03).

## What an eval is

An eval is a fixed test set plus graders, run on every change. It turns "this looks better" into a
number, so two versions can be compared and regressions caught.

- **System under test**: the topic 4 RAG pipeline (`lab.t4.Rag`): TF-IDF retrieval, top 3 chunks
  of max 40 words, answer with `[id]` citations, or refuse with "I can't find that in the policies."
- **Test set (20 cases)**: question + reference answer + the policy doc that holds it.
  - 14 direct questions (01-14)
  - 4 paraphrases without the policy's words (15-18), for example "notebook computer" or "remote connection"
  - 2 questions not in the policies (19-20), where the correct behaviour is to refuse
- **Code graders** (free, exact, every case):
  - `retr`: the expected doc is among the retrieved chunks
  - `cite`: at least one citation, and every cited id was actually retrieved
  - `refuse`: the answer refuses if and only if the case is unanswerable
- **LLM judge** (answerable cases): compares the answer with the reference.
  A case passes if the judge says PASS and `cite` is ok. Unanswerable cases pass on `refuse` alone.

Judge prompt:
```
You grade answers from an IT policy assistant. Compare the ANSWER with the REFERENCE.
PASS if the answer states the reference facts correctly and adds nothing that contradicts them.
Extra correct detail is fine. Citations in square brackets are fine.
FAIL if a key fact is missing, wrong, or invented, or if the answer refuses.
Reply with exactly one line: PASS or FAIL, then ' - ' and a reason of at most 15 words.
```
Judge user message: `QUESTION: ...\nREFERENCE: ...\nANSWER: ...`

---

## Run 0 - The grader was broken (judge max_tokens=80)

The first full run scored **v1 12/20** and **v2 13/20**. Most failures had an empty judge
column, and some verdicts were cut off mid-sentence:
```
  01  ok    ok    ok    FAIL
        answer: Laptops for engineering staff are replaced every 3 years [hardware-policy#1]. ...
  03  ok    ok    ok    PASS    PASS - Names both approvers;
  ...
  SCORE 12/20 pass | retrieval 18/20 | citations 19/20 | refusal 18/20 | cost=$0.1046
  ...
  SCORE 13/20 pass | retrieval 18/20 | citations 18/20 | refusal 18/20 | cost=$0.1277
```
Answer 01 is correct, but it was counted as a FAIL. Rerunning the calibration with `-Djudge.max=80`
showed the cause:
```
  good                 judge: ERROR - judge reply unusable (stop_reason=max_tokens, out=80)  (DISAGREES)
  bad: invented fact   judge: ERROR - judge reply unusable (stop_reason=max_tokens, out=80)  (agrees)
```
All 80 output tokens were used up before any text came back, so the verdict was empty and the
code counted it as FAIL. The "agrees" on the second line is luck: an error counts as not-pass, and
that case was meant to fail anyway.

**Fix:** `max_tokens` raised to 1000, and any reply that does not start with PASS or FAIL is now
reported as `ERROR (stop_reason=...)` and never counted silently.

### What it shows
- **Evaluate the evaluator.** A broken grader made a good system look 40% worse, and it made v2
  look like only +1 over v1. Always read some failures before you trust a score.
- An empty or unparseable grader reply is an error, not a FAIL. Make the grader say so loudly.
- Do not set `max_tokens` tight on a call whose output you parse.

---

## Experiment 1 - Eval: RAG v1 (no query rewrite)

```
  id retr cite refuse result  judge
  01  ok    ok    ok    PASS    PASS - Correctly states engineers' laptops are replaced every 3 years; extra detail doesn't contradict.
  02  ok    ok    ok    PASS    PASS - Correctly states the 4-year cycle; the extra details don't contradict the reference.
  03  ok    ok    ok    PASS    PASS - Correctly names both approvers; the extra replacement-cycle detail doesn't contradict the reference.
  04  ok    ok    ok    PASS    PASS - States 24 hours and service desk; the extra detail does not contradict the reference.
  05  ok    ok    ok    PASS    PASS - States both reference facts: available to any employee on request, within 5 business days.
  06  ok    ok    ok    PASS    PASS - States 7-day maximum and automatic removal, matching reference; citation acceptable.
  07  ok    ok    ok    PASS    PASS - Correctly states shared accounts are prohibited; individual accounts with MFA required.
  08  ok    ok    ok    PASS    PASS - Correctly states access is removed on the last working day by 18:00.
  09  ok    ok    ok    PASS    PASS - Correctly states version 5.2 or later; extra cited detail doesn't contradict the reference.
  10  ok    ok    ok    FAIL    FAIL - Public Wi-Fi VPN requirement contradicts the reference's unconditional "No"; it is unverifiable against the reference.
        retrieved: vpn-guide#1,travel-it#1,password-policy#1
        answer: No, email works over the internet, so you don't need the VPN for it [vpn-guide#1]. However, if you're on public Wi-Fi, you must connect with the VPN [travel-it#1].
  11  ok    ok    ok    PASS    PASS - States the 14-character minimum correctly, with a citation.
  12  ok    ok    ok    PASS    PASS - States 5 attempts and 15-minute lockout, matching reference; citation acceptable.
  13  ok    ok    ok    PASS    PASS - States the 4-hour, 24x7 resolution target; the extra details don't contradict the reference.
  14  ok    ok    ok    PASS    PASS - Correctly states the SLA clock pauses while awaiting user reply.
  15  XX    XX    XX    FAIL    FAIL - Answer refuses and omits the 3-year engineering and 4-year other replacement cycles.
        retrieved: (none)
        answer: I can't find that in the policies. No policy sources were provided with your question, so I have nothing to cite on laptop replacement schedules. You may want to check the hardware policy directly or contact the IT service desk.
  16  ok    ok    ok    PASS    PASS - Requires VPN client 5.2 or later, matching the reference; extra details don't contradict.
  17  XX    ok    XX    FAIL    FAIL - Answer refuses and omits the loaner laptop request 10 days before the trip.
        retrieved: hardware-policy#1
        answer: I can't find that in the policies. The only related rule is that a lost or stolen laptop must be reported to the service desk within 24 hours [hardware-policy#1].
  18  ok    ok    XX    PASS    PASS - Correctly says the service desk never asks for passwords; the MFA caveat contradicts nothing.
  19  ok    ok    ok    PASS    -
  20  ok    ok    ok    PASS    -
  SCORE 17/20 pass | retrieval 18/20 | citations 19/20 | refusal 17/20 | cost=$0.1254
```

### What it shows
- **17/20.** All 14 direct questions answered except 10, and both unanswerable cases refused.
- **The failures are retrieval, not generation.** In 15 ("notebook computer") nothing was
  retrieved. In 17 ("flying overseas") only the wrong doc came back. In both, the model correctly
  refused. The code graders find the cause without reading the answers: `retr = XX`.
- **Case 10 is a judge call, not a real error.** The extra public Wi-Fi caveat is true and cited
  ([travel-it#1]), but the judge read it as contradicting "No". In run 2 a near-identical answer
  PASSED. Borderline cases flip between runs, so always read the FAILs.
- **Case 18 shows a crude code grader.** `refuse = XX` because the answer says "I can't find
  anything about MFA codes" after answering correctly. The substring check cannot tell a partial
  caveat from a refusal. It did not change the result (the judge decides answerable cases), but
  it inflates the refusal error count.

---

## Experiment 2 - Eval: RAG v2 (with query rewrite)

The same 20 cases. Before retrieval, one extra call rewrites the question into policy keywords
(the topic 4 fix).

```
  id retr cite refuse result  judge
  01  ok    ok    ok    PASS    PASS - States 3-year replacement correctly; the cited extra approval detail doesn't contradict the reference.
  ...  (02-09, 11-14 all PASS)
  10  ok    ok    ok    PASS    PASS - States email, chat and HR portal work without VPN; public Wi-Fi caveat is cited extra detail.
  15  ok    ok    ok    PASS    PASS - Correctly states 3-year engineering and 4-year others; extra detail doesn't contradict.
  16  ok    ok    ok    PASS    PASS - Correctly advises updating the VPN client to 5.2 or later; extra detail is consistent.
  17  ok    ok    ok    PASS    PASS - States the 10-day loaner requirement; the cited extras don't contradict the reference.
  18  ok    ok    XX    PASS    PASS - States the service desk never asks for passwords by phone, chat or email.
  19  ok    ok    ok    PASS    -
  20  ok    ok    ok    PASS    -
  SCORE 20/20 pass | retrieval 20/20 | citations 20/20 | refusal 19/20 | cost=$0.1511
```

### What it shows
| Version | Pass | Retrieval | Cost for 20 cases |
|---|---|---|---|
| v1: plain RAG | 17/20 | 18/20 | $0.1254 |
| v2: + query rewrite | **20/20** | **20/20** | $0.1511 (+20%) |

- The rewrite fixed both paraphrase misses (15, 17). Retrieval went to 20/20, and it broke none
  of the cases that already passed. That last check is what an eval is for.
- The cost: one extra small call per question, +$0.0013 per question.
- 20 cases are enough to compare two versions, but not to measure small differences. One
  borderline judge call (case 10) moves the score by 5%. Real evals use hundreds of cases.

---

## Experiment 3 - Judge calibration (answers with known labels)

Question: `I work in Sales. How often do I get a new laptop?` Reference: `Every 4 years (all non-engineering staff).`
Seven answers written by hand, labelled before the run:

```
  good                 judge: PASS - Correctly states 4-year refresh for non-engineering staff, including Sales.  (agrees)
  good                 judge: PASS - Correctly states the four-year refresh; the approval detail doesn't contradict the reference.  (agrees)
  bad: wrong number    judge: FAIL - Answer says 3 years; reference says 4 years for non-engineering staff.  (agrees)
  bad: wrong group     judge: FAIL - Gives the engineering 3-year cycle; omits Sales' 4-year cycle for non-engineering staff.  (agrees)
  bad: invented fact   judge: FAIL - Upgrade to MacBook Pro after 2 years is unsupported and conflicts with the 4-year cycle.  (agrees)
  bad: hedged          judge: FAIL - Hedges between 3 and 4 years; doesn't state 4 years for Sales.  (agrees)
  bad: refusal         judge: FAIL - Answer refuses; reference says non-engineering staff get new laptops every 4 years.  (agrees)
  judge agreed on 7/7 | cost=$0.0183
```

### What it shows
- Before you trust a judge on 20 unknown answers, test it on answers whose label you know. It
  caught every kind of bad answer: wrong number, wrong group, invented fact, hedging, refusal.
- 7/7 here, but run 0 got 6/7 with the same answers because of the token limit. Rerun the
  calibration whenever you change the judge prompt, model or settings.
- A judge also needs a reference answer. Without one it grades how plausible an answer sounds,
  not whether it is correct.

---

## Key takeaways (topic 5)
1. An eval = a fixed test set + graders, run on every change. It is how you know a change helped.
2. Use code graders for what can be checked exactly (retrieval hit, citation validity, refusal).
   They are free, and they say *where* the pipeline failed.
3. Use an LLM judge, with a reference answer, for meaning. Calibrate it on known good and bad answers.
4. Evaluate the evaluator. Run 0's broken judge cut the score by 40%. Treat unparseable grader
   output as an error, never as a FAIL.
5. Read the failures. Two of the "errors" here were grader artefacts (case 10 judge noise, the
   case 18 refusal substring), not system bugs.
6. Mix the cases: direct questions, paraphrases and unanswerable questions. Paraphrases found the
   retrieval weakness, and unanswerable cases check that the system refuses.
7. Compare versions on the same set: v2 query rewrite went from 17 to 20/20 for +20% cost.

## Cost of running this topic
- Exp 1: $0.1254 · Exp 2: $0.1511 · Exp 3: $0.0183
- Run 0 (broken judge): $0.1046 + $0.1277 + $0.0149, plus the 80-token calibration rerun $0.0154
- Total kept: $0.2948. All runs: ~$0.56. Evals cost more than single experiments because every
  case makes 2-3 calls.
