# llm-lab

Hands-on work for the Q3 2026 Atlas goal **Applied AI / LLM Development** (25% weight, self-update locks 07 Dec 2026).

## Setup
Java 21 + Maven. `ANTHROPIC_API_KEY` must be set in your environment.
```bash
mvn -q compile exec:java                      # topic 1, all experiments
mvn -q compile exec:java -Dexec.args=5        # just experiment 5
mvn -q compile exec:java -Dtopic=lab.t2.Prompting   # later topics
```
Code lives in `src/main/java/lab/` (`common/Lab.java` = shared client, `t1/`, `t2/`, ...).
Each `0N-*` folder holds that topic's `NOTES.md` (your Atlas evidence).

## Plan & progress

| # | Topic | Folder | Target | Atlas % | Done |
|---|---|---|---|---|---|
| 1 | LLM fundamentals | `01-fundamentals` | Nov 18 | +10 | [x] |
| 2 | Prompt engineering (zero/few-shot, structured JSON) | `02-prompting` | Nov 21 | +15 | [x] |
| 3 | Tool use / function calling (agent loop, 2-3 tools) | `03-tool-use` | Nov 25 | +15 | [ ] |
| 4 | RAG basics (chunk, embed, retrieve, cite) | `04-rag` | Nov 29 | +15 | [ ] |
| 5 | Evaluation & reliability (20-case eval, LLM judge) | `05-evals` | Dec 2 | +15 | [ ] |
| 6 | Capstone: Ask AI in the Phase 2 project | `06-capstone` | Dec 6 | +30 | [ ] |

After each topic: commit, fill the folder's `NOTES.md`, then on Atlas **Update Progress** (log only the increase) plus **Add Evidence** (repo link + screenshot).
