# Topic 3 - Tool use (function calling): notes

Run (PowerShell needs both -D args quoted): `mvn -q compile exec:java "-Dtopic=lab.t3.ToolUse" "-Dexec.args=N"` (N = 1-4).
Code: `src/main/java/lab/t3/ToolUse.java`. Model: `claude-opus-5-5` ($4 in / $20 out per 1M tokens), `max_tokens=2000`.
Outputs below are copied exactly from the console run (2026-12-01).

## How tool use works

The model never runs anything. The loop is:

1. We send the question plus a list of tools (name, description, JSON schema for the input).
2. If the model wants data, it stops with `stop_reason=tool_use` and returns `tool_use` blocks:
   tool name + JSON input + an id.
3. **Our code** runs the tool and sends back a `tool_result` block with the same id (and
   `is_error=true` if it failed).
4. Repeat until `stop_reason=end_turn`. That repeat is the **agent loop**.

Every call re-sends the whole conversation, including the tool definitions and all earlier
results, so input tokens grow with each step.

## The tools (fake service-desk data in memory)

```
lookup_ticket(ticket_id)  "Get one service-desk ticket by its ID: title, priority, status, assignee, opened time."
get_sla(priority)         "Get the SLA (response and resolution targets) for a priority level."
search_kb(query)          "Search knowledge-base articles for known fixes. Returns matching article text."
```
Data: INC-1042 = P2 printer ticket opened 2026-12-01T09:10, Network team, In Progress.
SLA P2 = `respond 1 hour, resolve 8 business hours (Mon-Fri 09:00-18:00)`. KB-311 = the printer DHCP fix.

System prompt (experiments 1-4):
```
You help service-desk engineers. Use the tools to look up facts; never guess ticket data.
The current time is 2026-12-01 15:00 (Tuesday). Answer in at most 4 short lines.
```

---

## Experiment 1 - Single tool call

User: `Who is working on INC-1042 and what is its status?`

```
  [call 1] stop_reason=tool_use in=703 out=59
    tool_use  lookup_ticket {ticket_id=INC-1042}
    tool_result {"id":"INC-1042","title":"3rd floor printer shows offline on laptops","priority":"P2","status":"In
Progress","assignee":"Network team","opened":"2026-12-01T09:10"}
  [call 2] stop_reason=end_turn in=837 out=112
    model says: INC-1042 ("3rd floor printer shows offline on laptops") is **In Progress**.
    It's assigned to the **Network team**. The ticket doesn't name a specific engineer.
    It's a P2 opened today at 09:10, so it has been open for about 5h50m.
  TOTAL calls=2 in=1540 out=171 cost=$0.00958
```

### What it shows
- One question = **2 API calls**: one to ask for the tool, one to answer with its result.
- The model picked the right tool and filled `ticket_id` correctly from the question.
- `in=703` for a one-line question: the 3 tool definitions cost ~600 input tokens on every call.
- It stayed honest: "doesn't name a specific engineer" instead of inventing a person.

---

## Experiment 2 - Agent loop with 3 tools

User: `How long until INC-1042 breaches its resolution SLA, and what fix should the engineer try?`

```
  [call 1] stop_reason=tool_use in=717 out=59
    tool_use  lookup_ticket {ticket_id=INC-1042}
    tool_result {"id":"INC-1042","title":"3rd floor printer shows offline on laptops","priority":"P2","status":"In
Progress","assignee":"Network team","opened":"2026-12-01T09:10"}
  [call 2] stop_reason=tool_use in=851 out=101
    tool_use  get_sla {priority=P2}
    tool_result respond 1 hour, resolve 8 business hours (Mon-Fri 09:00-18:00)
    tool_use  search_kb {query=printer offline laptops}
    tool_result KB-311 Printer shows 'offline' but its own screen is normal: the printer got a new IP from DHCP. Fix:
re-add the printer by its current IP, or reserve its IP in DHCP.
  [call 3] stop_reason=end_turn in=1111 out=261
    model says: INC-1042 (P2, 3rd-floor printer offline) breaches its resolution SLA at **17:10 today**, about **2h10m
from now**.
    - P2 must be resolved within 8 business hours (Mon–Fri 09:00–18:00), and it was opened at 09:10 today.
    - **Fix (KB-311):** the printer probably got a new IP from DHCP. Re-add it on the laptops using its current IP. To
stop it happening again, reserve its IP in DHCP.
    - KB-311 only applies if the printer's own screen looks normal, so check that first.
  TOTAL calls=3 in=2679 out=421 cost=$0.01914
```

Hand check: opened 09:10 + 8 business hours = 17:10 the same day (before 18:00). At 15:00 that is 2h10m. Correct.

### What it shows
- The model **planned on its own**: first the ticket (it needs the priority), then SLA and KB.
- Call 2 had **two tool_use blocks in one turn** (parallel tool calls): `get_sla` and `search_kb`
  did not depend on each other, so it asked for both at once. Our loop must handle a list.
- It turned the ticket title into a sensible search query (`printer offline laptops`).
- Input grew 717 -> 851 -> 1111 as results piled up. Total input 2,679 for one question.

---

## Experiment 3 - Tool returns an error

User: `What is the priority of INC-9999?`

```
  [call 1] stop_reason=tool_use in=698 out=59
    tool_use  lookup_ticket {ticket_id=INC-9999}
    tool_result (is_error) No ticket found with ID INC-9999
  [call 2] stop_reason=end_turn in=781 out=64
    model says: I couldn't find a ticket with the ID INC-9999, so I can't give you its priority.
    Can you check the ID? It may be a typo or use a different prefix, like REQ or CHG.
  TOTAL calls=2 in=1479 out=123 cost=$0.00838
```

### What it shows
- With `is_error=true` and a clear message, the model reported the failure and asked for a fix.
  It did not invent a priority.
- Write tool errors for the model to read: say what went wrong in plain words. A stack trace or
  an empty string gives it nothing to work with.

---

## Experiment 4 - Vague tool descriptions

Same three tools and data, but the model only sees:
```
tool_a(x)  "Gets data."     (really lookup_ticket)
tool_b(x)  "Gets data."     (really get_sla)
tool_c(x)  "Gets data."     (really search_kb)
```
User: `How long until INC-1042 breaches its resolution SLA?`

```
  [call 1] stop_reason=tool_use in=599 out=210
    model says: I'll check all three tools for the ticket, since their descriptions don't say which one has SLA data.
    tool_use  tool_a (really lookup_ticket) {x=INC-1042}
    tool_result {"id":"INC-1042","title":"3rd floor printer shows offline on laptops","priority":"P2","status":"In
Progress","assignee":"Network team","opened":"2026-12-01T09:10"}
    tool_use  tool_b (really get_sla) {x=INC-1042}
    tool_result (is_error) Unknown priority INC-1042
    tool_use  tool_c (really search_kb) {x=INC-1042}
    tool_result No articles found.
  [call 2] stop_reason=tool_use in=979 out=94
    model says: tool_b seems to look up by priority, so I'll ask it about P2.
    tool_use  tool_b (really get_sla) {x=P2}
    tool_result respond 1 hour, resolve 8 business hours (Mon-Fri 09:00-18:00)
  [call 3] stop_reason=end_turn in=1112 out=201
    model says: **INC-1042 breaches its resolution SLA in about 2 hours 10 minutes, at 17:10 today.**
    - It's a P2 opened today at 09:10, and P2 tickets must be resolved within 8 business hours (Mon–Fri 09:00–18:00).
    - The ticket is In Progress with the Network team.
    - I couldn't see any SLA pauses, so if the clock was paused at some point, the deadline will be later.
  TOTAL calls=3 cost=$0.02086
```

### What it shows
| Tools | Tool calls made | Wasted calls | Cost |
|---|---|---|---|
| good descriptions (exp 2, harder question) | 3 | 0 | $0.01914 |
| vague descriptions (easier question) | 4 | 2 | $0.02086 |

- With no descriptions the model **guessed by trial**: it called all three with the ticket ID,
  then read the error `Unknown priority INC-1042` and worked out what `tool_b` wants.
- It got the right answer, but only because our error message was informative. A silent failure
  would have left it stuck.
- That probing is unsafe for tools that **change** things (create, close, send). Never let the model
  guess a write tool. Name and describe every tool and parameter clearly.

---

## Key takeaways (topic 3)
1. The model only *asks* for a tool. Your code runs it, so your code controls permissions and
   validates inputs.
2. The agent loop: call, run every `tool_use`, return `tool_result` with the matching id, repeat
   until `end_turn`. Always cap the number of steps.
3. Expect several tool calls in one turn (parallel calls). Return a result for each one.
4. Tool definitions are input tokens on every call (~600 here for 3 tools), and the history grows
   each step. A multi-step answer costs several calls.
5. Return clear errors with `is_error=true`. The model uses them to recover or to ask the user.
6. Good names and descriptions are the tool's "prompt". Vague ones cause wasted, risky calls.

## Cost of running this topic
- Exp 1: $0.00958 · Exp 2: $0.01914 · Exp 3: $0.00838 · Exp 4: $0.02086
- Total: $0.05796
