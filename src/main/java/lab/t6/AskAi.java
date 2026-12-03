package lab.t6;

import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.fasterxml.jackson.core.type.TypeReference;
import lab.t3.ToolUse;
import lab.t4.Rag;

import java.util.*;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static lab.common.Lab.*;

/**
 * Topic 6 - Capstone: "Ask AI" over meeting transcripts.
 * Combines topic 2 (system prompt, refusal rule), topic 3 (agent loop + tools), topic 4 (retrieval +
 * citations) and topic 5 (eval with code graders + LLM judge).
 * Run all:   mvn -q compile exec:java "-Dtopic=lab.t6.AskAi"
 * Run one:   mvn -q compile exec:java "-Dtopic=lab.t6.AskAi" "-Dexec.args=2"   (1-2)
 */
public class AskAi {

    // ---- Data: fake sales-call transcripts. Each speaker turn is one chunk: <meeting-id>#<turn>. ----
    record Meeting(String id, String customer, String date, String owner, String title, List<String> turns) {}

    static final List<Meeting> MEETINGS = List.of(
            new Meeting("acme-2026-11-03", "Acme Corp", "2026-11-03", "Priya", "Acme discovery call", List.of(
                    "Priya: Thanks for joining. What prompted you to look at a new ticketing tool?",
                    "Raj (Acme IT head): Our current tool can't handle SLA pauses, so agents track them in spreadsheets.",
                    "Priya: How many agents would use the system?",
                    "Raj: About 45 agents across two shifts, in Pune and Leeds.",
                    "Raj: Budget is approved up to 30 lakh rupees per year.",
                    "Raj: We need SSO with Azure AD from day one. That is a hard requirement.",
                    "Priya: Action item for me: I'll send the SSO setup guide by Friday.",
                    "Raj: Our decision deadline is 15 December.")),
            new Meeting("acme-2026-11-20", "Acme Corp", "2026-11-20", "Priya", "Acme product demo", List.of(
                    "Priya: Today we demo the SLA pause rules.",
                    "Meena (Acme service desk lead): The pause on 'waiting for user' is exactly what we need.",
                    "Meena: One concern: your mobile app has no offline mode, and our field engineers lose signal in the plant.",
                    "Priya: Offline mode is on our roadmap for Q2 next year.",
                    "Raj: The price came in at 34 lakh, above our 30 lakh budget. We need a discount or fewer seats.",
                    "Priya: Action item for me: a revised quote for 40 seats by 25 November.",
                    "Raj: For context, Freshdesk quoted us 28 lakh.")),
            new Meeting("globex-2026-11-12", "Globex", "2026-11-12", "Arjun", "Globex renewal check-in", List.of(
                    "Arjun: This is the yearly renewal check-in.",
                    "Kim (Globex ops manager): Usage is up. We added 20 agents, so we are at 120 in total.",
                    "Kim: The weekly report export times out for date ranges longer than 90 days.",
                    "Arjun: That is a known bug. The fix is scheduled for the 2 December release.",
                    "Kim: We want to renew for 3 years if the export is fixed.",
                    "Arjun: Action item for me: confirm the fix date in writing by 15 November.",
                    "Kim: Our CFO also asked for quarterly invoicing instead of yearly.")),
            new Meeting("initech-2026-11-25", "Initech", "2026-11-25", "Priya", "Initech intro call", List.of(
                    "Priya: Quick intro call.",
                    "Sam (Initech CTO): We are a 12-person startup with no dedicated IT team.",
                    "Sam: We mainly need asset tracking for 60 laptops.",
                    "Priya: Our asset module handles that, including warranty alerts.",
                    "Sam: We can't commit until our funding round closes in January.",
                    "Priya: Action item for me: follow up in the second week of January.")));

    static final Rag.Index INDEX;
    static {
        List<Rag.Chunk> chunks = new ArrayList<>();
        for (Meeting m : MEETINGS)
            for (int i = 0; i < m.turns().size(); i++)
                chunks.add(new Rag.Chunk(m.id() + "#" + (i + 1), "[" + m.title() + ", " + m.date() + "] " + m.turns().get(i)));
        INDEX = new Rag.Index(chunks);
    }

    static List<Map.Entry<Rag.Chunk, Double>> search(String q, int k) { return INDEX.search(q, k); }

    static String sources(List<Map.Entry<Rag.Chunk, Double>> hits) {
        StringBuilder sb = new StringBuilder();
        for (var h : hits) sb.append("<source id=\"").append(h.getKey().id()).append("\">").append(h.getKey().text()).append("</source>\n");
        return sb.length() == 0 ? "No matching turns." : sb.toString();
    }

    static final String RULES = "You answer questions about our sales meetings. Use only the transcript turns you are given. "
            + "Cite every fact with the turn id in square brackets, like [acme-2026-11-03#4]. "
            + "If the transcripts do not contain the answer, say \"I can't find that in the meetings.\" Do not guess. "
            + "Answer in at most 4 short sentences or a short list.";

    // ---- Variant A: fixed pipeline. One retrieval on the raw question, top 4, one answer call. ----
    record Result(String answer, Set<String> seen, int calls, int toolCalls, double cost, List<String> trace) {}

    static Result pipeline(String q) {
        var hits = search(q, 4);
        Message m = CLIENT.messages().create(MessageCreateParams.builder().model(MODEL).maxTokens(600L).system(RULES)
                .addUserMessage("<sources>\n" + sources(hits) + "</sources>\n\nQuestion: " + q).build());
        Set<String> seen = new LinkedHashSet<>();
        hits.forEach(h -> seen.add(h.getKey().id()));
        return new Result(text(m).trim(), seen, 1, 0, costUsd(m.usage()), List.of("retrieved " + seen));
    }

    // ---- Variant B: agent. The model decides what to search, how often, and when to list meetings. ----
    static final List<Tool> TOOLS = List.of(
            ToolUse.tool("search_transcripts", "Keyword search over every meeting transcript. Returns up to 4 matching speaker "
                    + "turns with their ids. Use the words a speaker would say; search again with other words if needed.",
                    "query", "A few keywords"),
            ToolUse.tool("list_meetings", "List meetings with id, customer, date, owner and title.",
                    "customer", "Customer name, or 'all'"));

    static Result agent(String q) {
        MessageCreateParams.Builder b = MessageCreateParams.builder().model(MODEL).maxTokens(1500L)
                .system(RULES + " Use the tools to find turns before answering. Today is 2026-12-03.").addUserMessage(q);
        TOOLS.forEach(b::addTool);
        Set<String> seen = new LinkedHashSet<>();
        List<String> trace = new ArrayList<>();
        double cost = 0;
        int tools = 0;
        for (int step = 1; step <= 6; step++) {
            Message res = CLIENT.messages().create(b.build());
            cost += costUsd(res.usage());
            if (!res.stopReason().map(StopReason.TOOL_USE::equals).orElse(false))
                return new Result(text(res).trim(), seen, step, tools, cost, trace);
            b.addMessage(res);
            List<ContentBlockParam> results = new ArrayList<>();
            for (ToolUseBlock tu : res.content().stream().flatMap(c -> c.toolUse().stream()).toList()) {
                tools++;
                Map<String, Object> in = tu._input().convert(new TypeReference<Map<String, Object>>() {});
                String arg = String.valueOf(in.values().iterator().next());
                String out;
                if (tu.name().equals("search_transcripts")) {
                    var hits = search(arg, 4);
                    hits.forEach(h -> seen.add(h.getKey().id()));
                    out = sources(hits);
                    trace.add("search_transcripts(\"" + arg + "\") -> " + hits.stream().map(h -> h.getKey().id()).toList());
                } else {
                    StringBuilder sb = new StringBuilder();
                    for (Meeting m : MEETINGS)
                        if (arg.equalsIgnoreCase("all") || m.customer().toLowerCase().contains(arg.toLowerCase()))
                            sb.append(m.id()).append(" | ").append(m.customer()).append(" | ").append(m.date())
                                    .append(" | owner ").append(m.owner()).append(" | ").append(m.title()).append('\n');
                    out = sb.length() == 0 ? "No meetings for " + arg : sb.toString();
                    trace.add("list_meetings(\"" + arg + "\")");
                }
                results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder().toolUseId(tu.id()).content(out).build()));
            }
            b.addUserMessageOfContentBlockParams(results);
        }
        return new Result("STOPPED: hit 6 calls", seen, 6, tools, cost, trace);
    }

    // ---- Eval set: question + reference (null = not in the meetings, must refuse) ----
    record Case(int id, String q, String ref) {}

    static final List<Case> CASES = List.of(
            new Case(1, "How many agents does Acme have?", "About 45 agents across two shifts, in Pune and Leeds."),
            new Case(2, "What is Acme's budget?", "Up to 30 lakh rupees per year."),
            new Case(3, "What hard requirement did Acme state?", "SSO with Azure AD from day one."),
            new Case(4, "What concern came up in the Acme demo?", "The mobile app has no offline mode; field engineers lose signal in the plant."),
            new Case(5, "When will offline mode be available?", "Q2 next year (on the roadmap)."),
            new Case(6, "What did the competitor quote Acme?", "Freshdesk quoted 28 lakh."),
            new Case(7, "Why might Acme not buy at the quoted price?", "The 34 lakh quote is above their 30 lakh budget; they need a discount or fewer seats, and Freshdesk quoted 28 lakh."),
            new Case(8, "What does Globex need before renewing, and when is it coming?", "A fix for the weekly report export timing out on ranges over 90 days, scheduled for the 2 December release; then they renew for 3 years."),
            new Case(9, "How many agents does Globex have now?", "120 in total, after adding 20."),
            new Case(10, "What does Globex's CFO want?", "Quarterly invoicing instead of yearly."),
            new Case(11, "What does Initech need from us?", "Asset tracking for 60 laptops."),
            new Case(12, "List every action item Priya owns.", "Send the SSO setup guide to Acme by Friday; a revised quote for 40 seats for Acme by 25 November; follow up with Initech in the second week of January."),
            new Case(13, "Which customer cannot commit until next year, and why?", "Initech, because their funding round closes in January."),
            new Case(14, "Who complained about reports being too slow?", "Globex (Kim): the weekly report export times out for ranges over 90 days."),
            new Case(15, "What discount did we offer Acme?", null),
            new Case(16, "What is the annual contract value for Globex?", null));

    // ---- Graders (topic 5) ----
    static final String JUDGE = "You grade answers from a sales-meeting assistant. Compare the ANSWER with the REFERENCE. "
            + "PASS if the answer states every reference fact correctly and adds nothing that contradicts it. "
            + "Extra correct detail and citations in square brackets are fine. "
            + "FAIL if a key fact is missing, wrong, or invented, or if the answer refuses. "
            + "Reply with exactly one line: PASS or FAIL, then ' - ' and a reason of at most 15 words.";

    static String[] judge(String q, String ref, String ans) {
        Message m = CLIENT.messages().create(MessageCreateParams.builder().model(MODEL).maxTokens(1000L).system(JUDGE)
                .addUserMessage("QUESTION: " + q + "\nREFERENCE: " + ref + "\nANSWER: " + ans).build());
        String line = text(m).trim();
        if (!line.startsWith("PASS") && !line.startsWith("FAIL"))
            line = "ERROR - judge reply unusable (stop_reason=" + m.stopReason().map(Object::toString).orElse("?") + ")";
        return new String[]{line, String.valueOf(costUsd(m.usage()))};
    }

    static List<String> citations(String ans) {
        List<String> out = new ArrayList<>();
        Matcher mt = Pattern.compile("\\[([a-z0-9-]+#\\d+)]").matcher(ans);
        while (mt.find()) out.add(mt.group(1));
        return out;
    }

    static boolean refused(String ans) { return ans.toLowerCase().replace('’', '\'').contains("can't find that in the meetings"); }

    static void eval(String name, java.util.function.Function<String, Result> system) {
        System.out.println("\n### " + name);
        DoubleAdder cost = new DoubleAdder();
        List<String[]> rows = CASES.parallelStream().map(c -> {
            Result r = system.apply(c.q());
            cost.add(r.cost());
            List<String> cited = citations(r.answer());
            boolean citeOk = c.ref() == null || (!cited.isEmpty() && r.seen().containsAll(cited));
            boolean refuseOk = refused(r.answer()) == (c.ref() == null);
            String j = "-";
            boolean pass;
            if (c.ref() == null) pass = refuseOk;
            else {
                String[] v = judge(c.q(), c.ref(), r.answer());
                cost.add(Double.parseDouble(v[1]));
                j = v[0];
                pass = j.startsWith("PASS") && citeOk;
            }
            return new String[]{String.format("%02d", c.id()), citeOk ? "ok" : "XX", refuseOk ? "ok" : "XX",
                    pass ? "PASS" : "FAIL", String.valueOf(r.calls()), String.valueOf(r.toolCalls()), j, r.answer().replace("\n", " ")};
        }).sorted(Comparator.comparing(a -> a[0])).toList();
        int pass = 0, calls = 0, tools = 0;
        System.out.println("  id cite refuse result calls tools judge");
        for (String[] a : rows) {
            System.out.printf("  %s  %s    %s    %s    %s     %s    %s%n", a[0], a[1], a[2], a[3], a[4], a[5], a[6]);
            if (a[3].equals("FAIL")) System.out.println("        answer: " + a[7]);
            pass += a[3].equals("PASS") ? 1 : 0;
            calls += Integer.parseInt(a[4]);
            tools += Integer.parseInt(a[5]);
        }
        System.out.printf("  SCORE %d/%d pass | API calls %d (%.1f per question) | tool calls %d | cost=$%.4f%n",
                pass, CASES.size(), calls, calls / (double) CASES.size(), tools, cost.sum());
    }

    public static void main(String[] args) {
        String only = args.length > 0 ? args[0] : null;
        if (only == null || only.equals("1")) demo();
        if (only == null || only.equals("2")) {
            System.out.println("\n## 2. Eval: fixed pipeline vs agent (16 cases)");
            eval("A. Fixed pipeline (top 4 on the raw question, 1 call)", AskAi::pipeline);
            eval("B. Agent (search_transcripts + list_meetings)", AskAi::agent);
        }
    }

    // 1. Two questions, both variants side by side, with the agent's tool trace.
    static void demo() {
        System.out.println("\n## 1. Demo: pipeline vs agent");
        for (String q : List.of("List every action item Priya owns.", "Who complained about reports being too slow?")) {
            System.out.println("\nQ: " + q);
            Result p = pipeline(q);
            System.out.printf("  [pipeline] %s | calls=1 cost=$%.5f%n  answer: %s%n", p.trace().get(0), p.cost(), p.answer().replace("\n", "\n          "));
            Result a = agent(q);
            a.trace().forEach(t -> System.out.println("  [agent] " + t));
            System.out.printf("  [agent] calls=%d tools=%d cost=$%.5f%n  answer: %s%n", a.calls(), a.toolCalls(), a.cost(), a.answer().replace("\n", "\n          "));
        }
    }
}
