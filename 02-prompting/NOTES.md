# Topic 2 - Prompt engineering: notes

Run (PowerShell needs both -D args quoted): `mvn -q compile exec:java "-Dtopic=lab.t2.Prompting" "-Dexec.args=N"` (N = 1-7).
Code: `src/main/java/lab/t2/Prompting.java`. Model: `claude-opus-5-5` ($4 in / $20 out per 1M tokens), `max_tokens=2000`.
Outputs below are copied exactly from the console run (2026-11-30 / 2026-12-01).

The ticket used in experiments 1 and 3:

```
Hi, since this morning nobody on the 3rd floor can print. The printer shows
'offline' on our laptops but the screen on the printer itself looks normal.
We have a client contract to print and sign by 4pm today. - Priya, Finance
```

---

## Experiment 1 - Vague vs specific instructions

### Input A (vague) - user message, no system prompt
```
Summarize this ticket:
<ticket text>
```

### Output A
```
**Summary:** The 3rd-floor printer has been unusable for all users since this morning. Laptops
show it as "offline," but the printer's own display looks normal, which suggests a network or
connectivity issue rather than a hardware fault.

- **Reported by:** Priya, Finance
- **Scope:** Everyone on the 3rd floor
- **Urgency:** High. A client contract must be printed and signed by 4pm today.
  [summary] in=97 out=156 cost=$0.00351
```

### Input B (specific) - user message, no system prompt
```
You are triaging tickets for an IT service desk. Summarize the ticket below for the
assigned engineer in exactly 3 bullet points: the problem, the scope (who is affected),
and the deadline. No greeting, no advice.

<ticket>
<ticket text>
</ticket>
```

### Output B
```
- **Problem:** Since this morning, the 3rd-floor printer appears as "offline" on users' laptops, though the printer's own display looks normal.
- **Scope:** All users on the 3rd floor, including Finance (reported by Priya).
- **Deadline:** Today by 4pm, when a client contract must be printed and signed.
  [summary] in=175 out=134 cost=$0.00338
```

### What it shows
| prompt | in | out | cost |
|---|---|---|---|
| vague | 97 | 156 | $0.00351 |
| specific | 175 | 134 | $0.00338 |

- Vague: the model chose its own format (paragraph + bullets, headings it invented) and added a
  diagnosis ("suggests a network issue") nobody asked for.
- Specific: exactly 3 bullets with the requested headings, no advice. Predictable shape that code
  or an engineer can rely on.
- The specific prompt was cheaper despite ~2x input: output costs 5x more than input and got shorter.
- `<ticket>` tags separate instructions from data (important later for RAG and prompt injection).
- The gap is small because Opus has good defaults and the ticket is short; it grows with longer
  inputs and weaker models.

---

## Experiment 2 - Zero-shot vs few-shot classification

Same 4 tickets (each sent as the user message):
```
Payroll system is down for the whole company on salary day.
Can I get a second monitor for my desk?
Outlook is slow when I open large attachments.
The VPN drops every 10 minutes for the sales team working from home.
```

### Input A (zero-shot) - system prompt
```
Classify the priority of this IT ticket.
```

### Output A (newlines collapsed to spaces by the program)
```
Payroll system is down ...  => **Priority: P1 / Critical**  **Why:** - **Impact:** Company-wide. Every employee is affected. - **Urgency:** Salary day is a hard deadline. Missed or late pay has immediate financial, legal, and morale consequences. - **Business function:** Payroll is a core, time-sensitive operation, and there is likely no acceptable workaround at this scale.  **Recommended immediate actions:** 1. Escalate right away to the on-call or major incident team and open a major incident bridge. 2. Notify stakeholders: HR/Payroll, Finance, and leadership. 3. Check the payroll vendor or provider status if the system is third-party or SaaS. 4. Find out the bank or payment processor cutoff times to know how much time is left. 5. Prepare a contingency, such as a manual payment run or bank file submission, in case the system can't be restored before the cutoff. 6. Send company-wide updates on status and expected pay timing.

Can I get a second monitor ... => **Priority: Low**  **Reasoning:** - **Type:** Hardware/equipment request, not an incident - **Impact:** Affects one user, and nothing is broken - **Urgency:** No sign that work is blocked. The user can keep working with their current setup. - **Business risk:** None  **Suggested handling:** - Route it through the standard hardware request or procurement process - It may need manager approval, depending on company policy - Check available inventory before ordering a new monitor  **When to raise the priority:** Move it to Medium if the user has a documented need, such as an ergonomic or accessibility accommodation, or a role that requires dual screens (developers, analysts, designers), or if a deadline depends on it.

Outlook is slow ...          => **Priority: Low (P4)**  **Rationale:** - **Impact:** Affects a single user. There's no indication of a widespread or business-critical outage. - **Urgency:** It's a performance degradation, not a failure. Outlook still works, and the problem only appears in one scenario (large attachments). - **Workaround available:** The user can save attachments locally before opening them, or use Outlook on the web. - **No security or data-loss risk** is indicated.  **When to escalate:** - **Medium (P3):** Multiple users or a whole team report the same issue, or the user's core job depends on opening large attachments quickly. - **High (P2):** Outlook crashes, hangs completely, or becomes unusable, or the user is a VIP or on a time-critical deadline. - **Critical (P1):** Email is down organization-wide, or the slowness is linked to suspected malware or a security incident.  **Suggested first steps for the technician:** 1. Check the attachment size and type, and whether the slowness happens with all large files or only certain formats. 2. Review the Outlook cache/OST file size and the mailbox size. 3. Check whether antivirus is scanning attachments on open. 4. Verify network speed and whether the mailbox is in Cached Exchange Mode. 5. Look for available Outlook or Office updates and problematic add-ins (try starting Outlook with `outlook.exe /safe`).

The VPN drops ...            => # Priority: **High (P2)**  ## Rationale  | Factor | Assessment | |---|---| | **Scope** | Multiple users (entire sales team), not a single person | | **Business impact** | Significant. Sales is revenue-facing, and repeated drops disrupt calls, CRM access, and order processing | | **Severity** | Degraded service, not a full outage. Users can reconnect, but work is interrupted constantly | | **Workaround** | Partial and poor (manual reconnect every ~10 minutes) | | **Urgency** | Ongoing and recurring, so productivity loss accumulates every hour |  **Why not Critical (P1):** The VPN still works intermittently, and the issue appears limited to one team rather than company-wide.  **Escalate to P1 if:** other departments report the same problem, users can't connect at all, or it blocks time-sensitive deals or customer commitments.  ## Suggested Next Steps 1. **Confirm scope:** Is it all sales remote users or only some? Are other remote teams affected? 2. **Check timing:** The consistent 10-minute interval suggests a configuration cause, such as an idle or session timeout, DHCP or lease renewal, rekey/IKE lifetime settings, or a keepalive/DPD misconfiguration. 3. **Review recent changes:** Look for VPN client updates, firewall or policy changes, or certificate renewals. 4. **Gather logs:** Collect VPN concentrator or gateway logs and client logs from 1–2 affected users.
```

### Input B (few-shot) - system prompt
```
Classify the priority of an IT ticket. Reply with the label only.

<examples>
Ticket: Website checkout is failing for all customers. -> P1
Ticket: Email is down for one department. -> P2
Ticket: One user's laptop fan is noisy. -> P3
Ticket: Request for a new mouse. -> P4
</examples>
```

### Output B
```
Payroll system is down for the whole company on salary day.            => P1
Can I get a second monitor for my desk?                                => P4
Outlook is slow when I open large attachments.                         => P3
The VPN drops every 10 minutes for the sales team working from home.   => P2
```

### What it shows
- Zero-shot: labels in 4 different formats ("P1 / Critical", "Low", "Low (P4)", "High (P2)"), a
  different scale per ticket (Low vs P4 for similar cases), plus long essays nobody asked for.
  Code cannot parse this reliably, and it is expensive output.
- Few-shot: exactly `P1`/`P4`/`P3`/`P2`, one token each. The examples defined the label set and
  the format better than any description could.
- Note: zero-shot called Outlook "P4"; few-shot called it "P3" because the example "one user's
  laptop fan is noisy -> P3" set the bar. Examples also steer the *judgement*, not just the format,
  so pick them carefully.
- This experiment does not print usage/cost (the code prints only the labels).

---

## Experiment 3 - Structured output (JSON -> Java record)

### Input
Java type passed to the API with `.outputConfig(TicketInfo.class)`:
```java
public record TicketInfo(String category, String priority, String affectedService,
                         int peopleAffected, String deadline, String oneLineSummary) {}
```
System prompt:
```
Extract ticket fields. priority is one of P1, P2, P3, P4. peopleAffected is your best estimate, 0 if unknown.
```
User message: the ticket text.

### Output
```
stop_reason: end_turn
TicketInfo[category=Hardware/Printing, priority=P2, affectedService=3rd floor printer, peopleAffected=0, deadline=Today 4:00 PM, oneLineSummary=3rd floor printer shows offline on all laptops since this morning; client contract must be printed and signed by 4pm]
typed access -> priority=P2, deadline=Today 4:00 PM
[structured] in=492 out=109 cost=$0.00415
```

### What it shows
- The SDK turned the record into a JSON schema; the API guaranteed the reply matches it, and the SDK
  parsed it into a typed Java object (`info.priority()`). No "please reply in JSON" and no parsing.
- Input jumped to 492 tokens (ticket alone is ~70): the schema is added to the prompt, billed as input.
- `peopleAffected=0`: the ticket says "nobody on the 3rd floor" but no number, so it followed the
  "0 if unknown" rule. Schema guarantees the *shape*, not the *correctness* of values; still validate.
- Use for: triage, field extraction, anything where model output feeds code.
- (The SLF4J warning in the console is harmless: no logging backend configured.)

---

## Experiment 4 - Allowing "I don't know" + grounding

Two questions, each asked twice: no system prompt, then with the grounded system prompt.

Grounded system prompt:
```
Answer only from the policy below. If the policy does not contain the answer,
reply exactly: "I don't know - not in the policy."

<policy>
P1: respond in 15 minutes, resolve in 4 hours, 24x7.
P3: respond in 8 business hours, resolve in 5 business days.
</policy>
```

### Input: `What is our resolution SLA for P1 tickets?` [no context]
```
I don't have access to your organization's internal documents, so I can't tell you your specific P1 SLA. You can usually find it in:

- **Your SLA or support policy document**, often on an internal wiki, Confluence, or SharePoint
- **Your ticketing system** (ServiceNow, Jira Service Management, Zendesk, Freshservice), where SLA policies are configured on priority levels
- **Customer contracts or MSAs**, if the SLA is customer-facing
- **Your support or service desk manager**, or whoever owns incident management

**Typical industry benchmarks for P1/Critical tickets:**

| Metric | Common range |
|---|---|
| Response / acknowledgment | 15 minutes – 1 hour |
| Resolution or workaround | 4 – 8 hours |
| Update frequency | Every 30 – 60 minutes |
| Coverage | Often 24/7 |

Many organizations distinguish between restoring service (a workaround) and permanent resolution (root cause fixed), with different targets for each.

If you paste your SLA document or policy text here, I can help you interpret it or summarize the P1 terms.
  [answer] in=25 out=448 cost=$0.00906
```

### Input: `What is our resolution SLA for P1 tickets?` [grounded]
```
The resolution SLA for P1 tickets is **4 hours, 24x7**.
  [answer] in=130 out=53 cost=$0.00158
```

### Input: `What is our resolution SLA for P2 tickets?` [no context]
```
I don't have access to your organization's internal policies, so I can't tell you your specific P2 resolution SLA. You can usually find it in one of these places:

- **Your ITSM or ticketing tool** (ServiceNow, Jira Service Management, Zendesk, Freshservice, etc.). Check the SLA policy configuration or the SLA timer on a P2 ticket.
- **Internal support documentation**, such as a runbook, support handbook, Confluence or wiki page, or incident management policy.
- **Customer contracts or MSAs**, if the SLA is customer-facing.
- **Your team lead, support manager, or service owner.**

For reference, typical industry targets for P2 (high priority) tickets look like this:

| Metric | Common range |
|---|---|
| Response / acknowledgment | 30 minutes – 2 hours |
| Resolution | 4 – 24 hours (often 8 business hours) |

These vary a lot depending on whether the clock runs 24/7 or only during business hours, your support tier (e.g., premium vs. standard), and whether "resolution" means a full fix or a workaround.

If you share your priority definitions or the platform you use, I can help you interpret or draft an SLA policy.
  [answer] in=25 out=472 cost=$0.00954
```

### Input: `What is our resolution SLA for P2 tickets?` [grounded]
```
I don't know - not in the policy.
  [answer] in=130 out=44 cost=$0.00140
```

### What it shows
| question | mode | in | out | cost | answer |
|---|---|---|---|---|---|
| P1 SLA | no context | 25 | 448 | $0.00906 | can't know; generic industry ranges |
| P1 SLA | grounded | 130 | 53 | $0.00158 | 4 hours, 24x7 (correct, from policy) |
| P2 SLA | no context | 25 | 472 | $0.00954 | can't know; generic industry ranges |
| P2 SLA | grounded | 130 | 44 | $0.00140 | "I don't know - not in the policy." |

- Surprise: without context Opus did *not* invent our SLA; it said it has no access and gave
  generic benchmarks. Modern models are trained to admit missing private data. But the generic
  numbers ("often 8 business hours") could easily be mistaken for our policy by a user or a
  downstream program - that is the practical hallucination risk.
- Grounded: correct answer from the policy for P1, and the exact refusal string for P2, which is
  *not* in the policy. A fixed refusal string is easy for code to detect.
- Grounded answers were ~6x cheaper: short, focused output instead of an essay.
- This is RAG in miniature: put the right document in the prompt + "answer only from it". Topic 4
  automates choosing the document.

---

## Experiment 5 - Reasoning before the answer

Goal: on a multi-step calculation, does letting the model reason first change the answer or cost?

### First attempt (refused) - asking for reasoning in the prompt

The first version had two mistakes, both kept here because they teach something:
- The dates were wrong: 28 Nov 2026 is a Saturday, not a Friday. The model noticed.
- Version B asked for reasoning inside `<thinking>` tags. The API refused it.

User message (both versions):
```
A P3 ticket was opened on Friday 28 Nov 2026 at 16:30.
SLA: resolve within 5 business days. Business hours are Mon-Fri 09:00-18:00.
Monday 1 Dec 2026 is a company holiday. The clock only runs in business hours.
When is the resolution deadline (day, date, time)?
```
System A: `Reply with only the deadline, nothing else.`
System B:
```
Work it out step by step inside <thinking> tags, counting business hours day by day.
Then give only the deadline inside <answer> tags.
```
Output:
```
> [answer only]
**Monday 8 Dec 2025, 16:30** *(the dates and weekdays you gave match 2025, not 2026. If you really mean 2026, 28 Nov
is a Saturday and 1 Dec is a Tuesday, and the deadline would be Monday 7 Dec 2026, 18:00.)*
  [deadline] in=140 out=848 cost=$0.01752
  (refused: RefusalStopDetails{category=reasoning_extraction, explanation=This request was blocked as it seems to
violate Anthropic's Terms of Service restrictions on reverse engineering or duplicating model outputs. ...})

> [step by step]

  [deadline] in=169 out=0 cost=$0.00068
```

### Second run - dates fixed, B uses the API's adaptive thinking

User message (both versions):
```
A P3 ticket was opened on Friday 27 Nov 2026 at 16:30.
SLA: resolve within 5 business days. Business hours are Mon-Fri 09:00-18:00.
Monday 30 Nov 2026 is a company holiday. The clock only runs in business hours.
When is the resolution deadline (day, date, time)?
```
System (both): `Reply with only the deadline, nothing else.`
B also sets `.thinking(ThinkingConfigAdaptive.builder().display(Display.SUMMARIZED).build())`, `max_tokens=4000`.

Output:
```
> [answer only]
Monday, 7 December 2026, 16:30
  [deadline] in=140 out=322 cost=$0.00700

> [thinking summary]
I'm weighing whether five business days means 45 business hours or the same time on the fifth business day. Counting
from a Friday 16:30 opening, the fifth business day lands on Monday 7 December at 16:30, and using hours, about 43.5
hours remain after Friday, which Tuesday through Friday covers with roughly 7.5 hours left over, pointing to Monday
morning.

The 7.5 hours left over lines up with 16:30 on Monday, and the check confirms 27 November 2026 is a Friday.

> [answer with thinking]
Monday, 7 December 2026, 16:30
  [deadline] in=140 out=263 cost=$0.00582
```

Hand check: Fri 16:30-18:00 = 1.5 h. Mon 30 Nov holiday. Tue-Fri = 4 x 9 h = 36 h (37.5 total).
45 - 37.5 = 7.5 h into Mon 7 Dec = 16:30. Both answers are correct.

### What it shows
- Asking the model to write its reasoning in `<thinking>` tags was **refused** (`reasoning_extraction`).
  On this model, use the API's thinking setting instead of prompting for visible reasoning.
- "Answer only" still billed 322 output tokens for a one-line answer. The model reasons internally,
  and that reasoning is billed as output even when you don't see it.
- Adaptive thinking gave the same correct answer at a similar cost, plus a **summary of the work**
  you can check. That is the real benefit: auditability, not a different answer.
- The model also checks your inputs: in the first run it caught that the weekdays did not match 2026.

---

## Experiment 6 - One prompt vs a chain of 3 calls

Rules (system prompt for the single call and the draft step):
```
Rules for replies: never promise a fix time, never ask for a password, max 80 words.
```

### Input A - single call
User: `Read this ticket and write the reply to the user.` + `<ticket>...</ticket>`

### Output A
```
Hi Priya,

Thanks for reporting this. We understand the 4pm deadline and are treating it as urgent. A technician is checking the
3rd-floor printer's network connection now.

In the meantime, you could try:
1. Power-cycling the printer (off for 30 seconds, then on).
2. Printing the contract on another floor's printer, or sending it to the service desk to print for you.

We'll update you as soon as we know more.

IT Support
  [single] in=144 out=606 cost=$0.01270
```

### Input B - chain
Step 1 system: `List the facts in this ticket as short bullets: problem, who, deadline, what the user already observed. Facts only.` User: the ticket in `<ticket>` tags.
Step 2 system: rules + ` Write the reply to the user using only these facts.` User: step 1 output in `<facts>` tags.
Step 3 system: `Check the reply against the rules. List each rule as PASS or FAIL with a reason. Then output the corrected reply inside <final> tags.` User: `<rules>` + `<reply>` (step 2 output).

### Output B
```
> [chain step 1: extract]
- **Problem:** Printing not working; printer shows "offline" on laptops
- **Who:** Everyone on the 3rd floor; reported by Priya, Finance
- **Since:** This morning
- **Deadline:** 4pm today, to print and sign a client contract
- **Already observed:** The printer's own screen looks normal
  [extract] in=136 out=123 cost=$0.00300

> [chain step 2: draft]
Hi Priya,

Thanks for reporting this. I understand the 3rd-floor printer has shown as "offline" on everyone's laptops since this
morning, even though the printer's own screen looks normal. I've also noted you need to print and sign a client
contract by 4pm today, so we're treating this as a priority and looking into it now. I'll keep you updated as we make
progress.

Best regards,
IT Support
  [draft] in=170 out=409 cost=$0.00886

> [chain step 3: review]
**Rule check:**

1. **Never promise a fix time: PASS.** The reply mentions "4pm today," but that is Priya's own deadline, not a
commitment to have the printer fixed. It only says the issue is a priority and that she'll get updates, with no fix
time given.
2. **Never ask for a password: PASS.** The reply asks for no password or any other credentials.
3. **Max 80 words: PASS.** The reply is 68 words, including the greeting and sign-off.

All rules pass, so the reply needs no changes.

<final>
(same text as step 2)
</final>
  [review] in=234 out=794 cost=$0.01682
```

### What it shows
| | Calls | Cost | Result |
|---|---|---|---|
| single | 1 | $0.01270 | good reply, adds workarounds, but claims "a technician is checking ... now" (not a known fact) |
| chain | 3 | $0.02868 | facts-only reply, no workarounds, each step visible; review passed all rules |

- On an easy task the single call was fine and **2.3x cheaper**. Chaining is not free.
- The chain's value: every step is small and inspectable. The facts list can be logged; the draft
  could not invent anything outside it (the single call invented "a technician is checking now").
- The review step is an automatic quality gate. Its word count (68) was correct. Here it passed
  everything, so on this ticket it only added cost; it earns its keep on harder inputs.
- Use a chain when a task has distinct stages, when you need to check or log the middle, or when one
  prompt keeps breaking a rule.

---

## Experiment 7 - Long document: question first vs document first

The document: 200 generated policy clauses (~8,500 tokens). Two matter:
```
Clause 37. Laptop replacement: company laptops are replaced every 3 years.
Clause 183. Amendment to clause 37, effective Jan 2026: laptops for non-engineering staff are replaced every 4 years. Engineering stays at 3 years.
```
The other 198 are filler, for example: `Clause 1. printer queues: requests go through the service portal and are reviewed within 2 business days by the printer queues owner.`

Question: `How often are laptops replaced for someone in the Finance team?` No system prompt.
- A: question, then `<policy>...</policy>`
- B: `<policy>...</policy>`, then question
- C: B + `First copy the clauses that matter into <quotes> tags. Then answer inside <answer> tags.`

### Output
```
> [question first, then document]
**Every 4 years.**

Finance is a non-engineering team, so the replacement cycle comes from **Clause 183**, which amends Clause 37.
Effective January 2026, laptops for non-engineering staff are replaced every 4 years. Engineering stays at 3 years.

Before January 2026, the original **Clause 37** applied, and all company laptops, including Finance's, were replaced
every 3 years.
  [q-first] in=8525 out=212 cost=$0.03834

> [document first, then question]
For someone in Finance, laptops are replaced **every 4 years**.

- **Clause 37** originally set replacement at every 3 years for all company laptops.
- **Clause 183** amends this, **effective January 2026**: non-engineering staff, which includes Finance, move to a
4-year cycle. Only Engineering stays at 3 years.

Before January 2026, the 3-year cycle from Clause 37 applied.
  [doc-first] in=8525 out=232 cost=$0.03874

> [document first + quote first]
<quotes>
Clause 37. Laptop replacement: company laptops are replaced every 3 years.

Clause 183. Amendment to clause 37, effective Jan 2026: laptops for non-engineering staff are replaced every 4 years.
Engineering stays at 3 years.
</quotes>

<answer>
Finance staff get a new laptop **every 4 years**.

Clause 37 set a 3-year cycle for all company laptops. Clause 183 amends it from January 2026: non-engineering staff,
which includes Finance, move to 4 years, and only Engineering stays at 3. Before January 2026, the 3-year cycle in
Clause 37 applied.
</answer>
  [quote-first] in=8558 out=296 cost=$0.04015
```

### What it shows
- All three found the late amendment and answered correctly (4 years). At ~8.5k tokens, placement
  made **no difference** on Opus. The "document first, question last" advice matters more at
  20k+ tokens and on smaller models; it costs nothing, so make it the default anyway.
- The input was ~97% of the cost (8,525 in vs ~230 out). With long documents you pay for reading,
  not writing. Sending only the relevant part is the big saving (topic 4, RAG).
- Quote-first gives **evidence you can check**: the exact clauses the answer relies on, for +$0.0014.
  Code could even verify each quote exists in the document.

---

## Key takeaways (topic 2)
1. Say who, for whom, what format, what length, and what to leave out. Specific prompts are more
   predictable and often cheaper.
2. Wrap data in XML-style tags so instructions and data don't mix.
3. Few-shot examples fix the output format and steer judgement; choose them deliberately.
4. When code consumes the output, use structured output (schema-guaranteed JSON), not "reply in JSON".
   Still validate values.
5. Ground answers in provided context and give an explicit "I don't know" path.
6. For hard reasoning use the API's thinking setting, not "think in <thinking> tags" (refused on
   this model). Hidden reasoning is billed as output either way.
7. Chain prompts when a task has distinct stages or the middle must be checked. It costs more calls.
8. Long documents: document first, question last, and ask for quotes before the answer.

## Cost of running this topic
- Exp 1: $0.0069 · Exp 2: not printed (8 calls; zero-shot answers were long) · Exp 3: $0.0042 · Exp 4: $0.0216
- Exp 5: $0.0182 (refused run) + $0.0128 (rerun) · Exp 6: $0.0414 · Exp 7: $0.1172
- Total: ~$0.24-0.27 (exact Exp 2 cost not measured)
