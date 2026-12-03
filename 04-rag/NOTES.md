# Topic 4 - RAG basics (chunk, embed, retrieve, cite): notes

Run (PowerShell needs both -D args quoted): `mvn -q compile exec:java "-Dtopic=lab.t4.Rag" "-Dexec.args=N"` (N = 1-4).
Code: `src/main/java/lab/t4/Rag.java`. Model: `claude-opus-5-5` ($4 in / $20 out per 1M tokens), `max_tokens=500`.
Outputs below are copied exactly from the console (2026-12-03).

## How RAG works

The model does not know our internal policies. RAG (retrieval-augmented generation) finds the
relevant text and puts it in the prompt:

1. **Chunk**: split each document into small pieces (here: up to N words, on sentence boundaries).
2. **Embed**: turn each chunk into a vector of numbers.
3. **Retrieve**: embed the question the same way, take the top-k chunks by cosine similarity.
4. **Generate**: send only those chunks, tagged with ids, and ask the model to answer from them
   and cite the ids.

**Embeddings in this lab are local TF-IDF vectors**: one number per word, weighted by how rare
the word is. They are free and show the full pipeline, but they only match exact words. A real
system uses a neural embedding model (for example Voyage) that also matches meaning, so "notebook"
lands near "laptop". Claude has no embeddings endpoint of its own. Experiment 3 shows this gap.

## Knowledge base (6 fake IT policies, in `Rag.java`)
`hardware-policy`, `access-policy`, `vpn-guide`, `password-policy`, `sla-policy`, `travel-it`.
Key facts: laptops are replaced every 3 years (engineering) or 4 years (everyone else); losing a
laptop twice in 12 months costs 25 percent; leavers lose access on their last day by 18:00.

System prompt (experiments 2-4):
```
You answer IT policy questions for employees. Use only the sources given.
Cite every fact with the source id in square brackets, like [hardware-policy#1].
If the sources do not contain the answer, say "I can't find that in the policies." Do not guess.
Answer in at most 3 short sentences.
```
User message format: `<sources><source id="...">chunk text</source>...</sources>` then `Question: ...`.

A self-check in the code compares every `[id]` in the answer with the ids that were retrieved,
and flags any it invented.

---

## Experiment 1 - No RAG (model alone)

System: `You answer IT policy questions for employees of our company. Answer in at most 3 short sentences.`
User: `My laptop is 3 years old and I work in Finance. Can I get a new one, and what if I lose it twice?`

```
  answer: I don't have access to our specific laptop refresh or loss policies, so I can't confirm whether a 3-year-old
Finance laptop qualifies for replacement. Please contact the IT Service Desk or check the IT policy page on the
intranet for refresh eligibility. Report any lost device to IT and Security immediately (especially in Finance, given
sensitive data), and they can explain what happens after repeated losses.
  [no-rag] in=75 out=185 cost=$0.00400
```

### What it shows
- The model has never seen our policy. Opus said so instead of inventing a rule, but the answer
  is useless to the employee.
- The facts are not in the model's training data, so a better prompt cannot fix this. The facts
  have to go into the prompt.

---

## Experiment 2 - RAG: chunk, embed, retrieve top 3, cite

Same question. Chunks of max 40 words.

```
  chunks=7 (max 40 words), vocabulary=139 words
  retrieved hardware-policy#1    score=0.368  "Laptops are replaced every 3 years for engineering staff and every 4 y..."
  retrieved vpn-guide#1          score=0.117  "The VPN client must be version 5.2 or later; older clients drop the co..."
  retrieved travel-it#1          score=0.113  "Before travel abroad, request a loaner laptop at least 10 days ahead. ..."
  answer: Not yet: Finance staff get a new laptop every 4 years, so a replacement at 3 years needs approval from your
department head and the IT manager [hardware-policy#1]. If you lose your laptop twice within 12 months, you pay 25
percent of its cost [hardware-policy#1]. You must also report any lost or stolen laptop to the service desk within 24
hours [hardware-policy#1].
  citations: hardware-policy#1  (all in retrieved set)
  [rag] in=471 out=214 cost=$0.00616
```

### What it shows
- The right chunk ranked first by a wide margin (0.368 vs 0.117).
- The answer is correct and specific: Finance is "other staff", so 4 years, and the 25 percent
  rule. Every fact is cited, and the citation check passed.
- The other two chunks only matched on "laptop". The model ignored them. Top-k always returns
  something, so the prompt must tell the model to use only what is relevant.
- Cost went from $0.00400 to $0.00616. The extra input is the retrieved text, and it is what made
  the answer correct.

---

## Experiment 3 - Retrieval miss (synonyms) and query rewrite

User: `How often do we get a new notebook computer?`

The policy says "laptop", never "notebook". The search drops chunks with a score of 0 (sending
unrelated text only costs tokens and invites wrong answers).

**First run (before the score filter, kept as a warning):** all three chunks scored 0.000, and
`hardware-policy#1` came first only because it is first in the list. The answer was right by luck.

**With the score filter:**
```
  answer: I can't find that in the policies. No policy sources were provided with your question, so I can't confirm the laptop replacement schedule. Please check the hardware policy or contact the IT service desk.
  citations: none  (all in retrieved set)
  [rag-miss] in=128 out=76 cost=$0.00203
```
Fix: ask the model to rewrite the question into search words first.
System: `Rewrite the user's question as a short search query of 4-8 keywords, using the words an IT policy document would use. Reply with the query only.`
```
  [rewrite] in=66 out=57 cost=$0.00140
  rewritten query: laptop hardware refresh cycle replacement schedule
  retrieved hardware-policy#1    score=0.280  "Laptops are replaced every 3 years for engineering staff and every 4 y..."
  retrieved travel-it#1          score=0.069  "Before travel abroad, request a loaner laptop at least 10 days ahead. ..."
  retrieved vpn-guide#1          score=0.055  "The VPN client must be version 5.2 or later; older clients drop the co..."
  answer: Laptops are replaced every 3 years for engineering staff and every 4 years for all other staff [hardware-policy#1]. An earlier replacement needs approval from both your department head and the IT manager [hardware-policy#1].
  citations: hardware-policy#1  (all in retrieved set)
  [rag-rewrite] in=448 out=134 cost=$0.00447
```

### What it shows
- **When retrieval fails, the whole answer fails.** The model cannot cite what it was not given.
  With "only use the sources", it refused correctly instead of guessing.
- Keyword vectors miss synonyms (notebook vs laptop). Two fixes:
  1. **Query rewrite** with the LLM (shown here): +$0.0014, and the right chunk came back first.
  2. A **neural embedding model**, which matches meaning directly. Most real systems use this,
     often together with keyword search ("hybrid search").
- Without a minimum score, top-k returns noise when nothing matches. On a small knowledge base the
  noise can even look correct, which hides the bug.

---

## Experiment 4 - Chunk size: 20 words vs whole document

User: `When is access removed for someone who is leaving?`

```
  -- max 20 words per chunk: 13 chunks
  retrieved access-policy#2      score=0.366  "Every user must sign in with their own account and MFA. Access for lea..."
  retrieved access-policy#1      score=0.287  "Access to production systems needs a ticket approved by the system own..."
  answer: Access for leavers is removed on their last working day by 18:00 [access-policy#2].
  citations: access-policy#2  (all in retrieved set)
  [chunks-20] in=255 out=56 cost=$0.00214
  -- max 1000 words per chunk: 6 chunks
  retrieved access-policy#1      score=0.470  "Access to production systems needs a ticket approved by the system own..."
  answer: Access for leavers is removed on their last working day by 18:00 [access-policy#1].
  citations: access-policy#1  (all in retrieved set)
  [chunks-1000] in=240 out=47 cost=$0.00190
```

### What it shows
| Chunk size | Chunks | Top hit | Citation points to | Input tokens |
|---|---|---|---|---|
| 20 words | 13 | access-policy#2 (0.366) | the exact 2 sentences | 255 |
| whole doc | 6 | access-policy#1 (0.470) | the whole access policy | 240 |

- Both answered correctly. These policies are only 50-70 words long, so chunk size barely changes
  the cost here.
- **Small chunks give precise citations**: a reader can check one sentence. A whole-doc citation
  just says "somewhere in this document".
- Whole docs score higher, because more words match. With real documents (pages, not paragraphs)
  each big chunk costs hundreds of tokens, and the answer can get lost in the middle.
- Chunks that are too small cut a fact in half: a rule in one sentence and its exception in the
  next. Common practice: a few hundred tokens per chunk with some overlap. Tune it with an eval
  (topic 5).

---

## Key takeaways (topic 4)
1. RAG puts facts into the prompt. Use it for private or changing knowledge. Prompting cannot add
   facts the model never saw.
2. Pipeline: chunk, embed, retrieve top-k, generate with ids, cite.
3. Retrieval is the weak link. If the right chunk is not retrieved, nothing downstream can save the
   answer. Measure retrieval separately.
4. Tell the model to use only the sources and to say when the answer is missing. Then a retrieval
   miss gives an honest "I can't find that" and not a guess.
5. Keyword vectors miss synonyms. Use neural embeddings, hybrid search, or an LLM query rewrite.
6. Use a minimum similarity score. Do not send noise just to fill k slots.
7. Check citations in code: every cited id must be one you actually sent.

## Cost of running this topic
- Exp 1: $0.00400 · Exp 2: $0.00616 · Exp 3: $0.00790 (miss + rewrite + answer) · Exp 4: $0.00404
- Total kept: $0.0221. The first run of exps 3-4, before the score filter, cost another ~$0.014.
