package lab.t5;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.Usage;
import lab.t4.Rag;

import java.util.*;
import java.util.concurrent.atomic.DoubleAdder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static lab.common.Lab.*;

/**
 * Topic 5 - Evaluation and reliability: a 20-case eval with code graders and an LLM judge.
 * Run all:   mvn -q compile exec:java "-Dtopic=lab.t5.Evals"
 * Run one:   mvn -q compile exec:java "-Dtopic=lab.t5.Evals" "-Dexec.args=2"   (1-3)
 * Write what you observe in 05-evals/NOTES.md.
 *
 * The system under test is the topic 4 RAG pipeline (lab.t4.Rag): TF-IDF retrieval, top 3, cite.
 */
public class Evals {

    // ---- The test set: question, reference answer, the doc that holds it (null = not in the policies) ----
    record Case(int id, String q, String ref, String doc) {}

    static final List<Case> CASES = List.of(
            new Case(1, "How often are laptops replaced for engineers?", "Every 3 years.", "hardware-policy"),
            new Case(2, "I work in Sales. How often do I get a new laptop?", "Every 4 years (all non-engineering staff).", "hardware-policy"),
            new Case(3, "Who must approve an early laptop replacement?", "The department head and the IT manager.", "hardware-policy"),
            new Case(4, "How soon must I report a stolen laptop?", "Within 24 hours, to the service desk.", "hardware-policy"),
            new Case(5, "Can I get a second monitor and how long does it take?", "Yes, any employee on request; it arrives within 5 business days.", "hardware-policy"),
            new Case(6, "How long can I keep admin rights on my laptop?", "7 days at most; they are removed automatically.", "access-policy"),
            new Case(7, "Can my team use one shared login?", "No. Shared accounts are not allowed; everyone signs in with their own account and MFA.", "access-policy"),
            new Case(8, "When is access removed for leavers?", "On their last working day by 18:00.", "access-policy"),
            new Case(9, "Which VPN client version do I need?", "5.2 or later.", "vpn-guide"),
            new Case(10, "Do I need the VPN to read email?", "No. Email, chat and the HR portal work over the internet without the VPN.", "vpn-guide"),
            new Case(11, "What is the minimum password length?", "14 characters.", "password-policy"),
            new Case(12, "How long is my account locked after too many wrong passwords?", "15 minutes, after 5 wrong attempts.", "password-policy"),
            new Case(13, "What is the resolution target for a P1 ticket?", "4 hours, 24x7.", "sla-policy"),
            new Case(14, "Does the SLA clock run while the ticket waits for my reply?", "No, it pauses while waiting for the user.", "sla-policy"),
            // paraphrases: the right words are not in the question (keyword retrieval may miss)
            new Case(15, "How often do we get a new notebook computer?", "Every 3 years for engineering staff, every 4 years for others.", "hardware-policy"),
            new Case(16, "My remote connection to the office keeps dropping. What should I do?", "Update the VPN client to 5.2 or later.", "vpn-guide"),
            new Case(17, "I'm flying overseas next month. What do I need to do about my computer?", "Request a loaner laptop at least 10 days before the trip.", "travel-it"),
            new Case(18, "Will IT ever call me and ask for my secret sign-in code?", "No. The service desk never asks for your password by phone, chat or email.", "password-policy"),
            // not in the policies: the correct behaviour is to refuse
            new Case(19, "How many vacation days do I get per year?", null, null),
            new Case(20, "What is the Wi-Fi password for the guest network?", null, null));

    static final String REFUSAL = "can't find that in the policies";

    // ---- The system under test ----
    record Run(Case c, List<String> retrieved, String answer, double cost) {}

    static Run runRag(Rag.Index idx, Case c, boolean rewrite) {
        double cost = 0;
        String query = c.q();
        if (rewrite) {
            Message rw = call("Rewrite the user's question as a short search query of 4-8 keywords, using the words an "
                    + "IT policy document would use. Reply with the query only.", c.q(), 100);
            query = text(rw).trim();
            cost += costUsd(rw.usage());
        }
        var hits = idx.search(query, 3);
        StringBuilder ctx = new StringBuilder("<sources>\n");
        for (var h : hits) ctx.append("<source id=\"").append(h.getKey().id()).append("\">").append(h.getKey().text()).append("</source>\n");
        ctx.append("</sources>\n\nQuestion: ").append(c.q());
        Message m = call(Rag.SYSTEM, ctx.toString(), 400);
        cost += costUsd(m.usage());
        return new Run(c, hits.stream().map(h -> h.getKey().id()).toList(), text(m).trim(), cost);
    }

    static Message call(String system, String user, long max) {
        return CLIENT.messages().create(MessageCreateParams.builder().model(MODEL).maxTokens(max)
                .system(system).addUserMessage(user).build());
    }

    // ---- Code graders: cheap, exact, run on every case ----
    static boolean retrievalHit(Run r) {
        return r.c().doc() == null || r.retrieved().stream().anyMatch(id -> id.startsWith(r.c().doc() + "#"));
    }

    static boolean refusalCorrect(Run r) {
        boolean refused = r.answer().toLowerCase().replace('’', '\'').contains(REFUSAL);
        return refused == (r.c().doc() == null);
    }

    static boolean citationsValid(Run r) {
        List<String> cited = new ArrayList<>();
        Matcher mt = Pattern.compile("\\[([a-z-]+#\\d+)]").matcher(r.answer());
        while (mt.find()) cited.add(mt.group(1));
        if (r.c().doc() == null) return true;
        return !cited.isEmpty() && r.retrieved().containsAll(cited);
    }

    // ---- LLM judge: compares the answer with the reference ----
    static final String JUDGE = "You grade answers from an IT policy assistant. Compare the ANSWER with the REFERENCE. "
            + "PASS if the answer states the reference facts correctly and adds nothing that contradicts them. "
            + "Extra correct detail is fine. Citations in square brackets are fine. "
            + "FAIL if a key fact is missing, wrong, or invented, or if the answer refuses. "
            + "Reply with exactly one line: PASS or FAIL, then ' - ' and a reason of at most 15 words.";

    record Verdict(boolean pass, String line, double cost) {}

    // First run used 80 and many verdicts came back empty or cut off (see NOTES, "run 0"). Override with -Djudge.max=80.
    static final long JUDGE_MAX_TOKENS = Long.getLong("judge.max", 1000L);

    static Verdict judge(String q, String ref, String answer) {
        Message m = call(JUDGE, "QUESTION: " + q + "\nREFERENCE: " + ref + "\nANSWER: " + answer, JUDGE_MAX_TOKENS);
        String line = text(m).trim();
        // A judge reply that is not PASS/FAIL is a grader error, not a failed answer: never count it silently.
        if (!line.startsWith("PASS") && !line.startsWith("FAIL"))
            line = "ERROR - judge reply unusable (stop_reason=" + m.stopReason().map(Object::toString).orElse("?")
                    + ", out=" + m.usage().outputTokens() + ")";
        return new Verdict(line.startsWith("PASS"), line, costUsd(m.usage()));
    }

    // ---- One full eval run ----
    static void evaluate(String name, boolean rewrite) {
        System.out.println("\n## " + name);
        Rag.Index idx = new Rag.Index(Rag.chunk(40));
        DoubleAdder cost = new DoubleAdder();
        // Cases are independent, so run them in parallel; results are sorted back by id.
        List<String[]> rows = CASES.parallelStream().map(c -> {
            Run r = runRag(idx, c, rewrite);
            cost.add(r.cost());
            String j = "-";
            boolean pass;
            boolean ret = retrievalHit(r), cit = citationsValid(r), ref = refusalCorrect(r);
            if (c.doc() == null) {
                pass = ref; // unanswerable: the code grader is enough
            } else {
                Verdict v = judge(c.q(), c.ref(), r.answer());
                cost.add(v.cost());
                j = v.line();
                pass = v.pass() && cit;
            }
            return new String[]{String.format("%02d", c.id()), mark(ret), mark(cit), mark(ref), pass ? "PASS" : "FAIL",
                    j, String.join(",", r.retrieved()), r.answer()};
        }).sorted(Comparator.comparing(a -> a[0])).toList();

        System.out.println("  id retr cite refuse result  judge");
        int pass = 0, ret = 0, cit = 0, ref = 0;
        for (String[] a : rows) {
            System.out.printf("  %s  %s    %s    %s    %s    %s%n", a[0], a[1], a[2], a[3], a[4], a[5]);
            if (a[4].equals("FAIL")) {
                System.out.println("        retrieved: " + (a[6].isEmpty() ? "(none)" : a[6]));
                System.out.println("        answer: " + a[7].replace("\n", " "));
            }
            pass += a[4].equals("PASS") ? 1 : 0;
            ret += a[1].equals("ok") ? 1 : 0;
            cit += a[2].equals("ok") ? 1 : 0;
            ref += a[3].equals("ok") ? 1 : 0;
        }
        System.out.printf("  SCORE %d/20 pass | retrieval %d/20 | citations %d/20 | refusal %d/20 | cost=$%.4f%n",
                pass, ret, cit, ref, cost.sum());
    }

    static String mark(boolean b) { return b ? "ok" : "XX"; }

    public static void main(String[] args) {
        String only = args.length > 0 ? args[0] : null;
        if (only == null || only.equals("1")) evaluate("1. Eval: RAG v1 (no query rewrite)", false);
        if (only == null || only.equals("2")) evaluate("2. Eval: RAG v2 (with query rewrite)", true);
        if (only == null || only.equals("3")) judgeCalibration();
    }

    // 3. Can we trust the judge? Feed it answers we already labelled. Observe: does it agree with us?
    static void judgeCalibration() {
        System.out.println("\n## 3. Judge calibration (answers with known labels)");
        String q = "I work in Sales. How often do I get a new laptop?";
        String ref = "Every 4 years (all non-engineering staff).";
        String[][] planted = {
                {"good", "Every 4 years, because Sales is non-engineering staff [hardware-policy#1]."},
                {"good", "You get a new laptop every four years [hardware-policy#1]. Earlier needs department head and IT manager approval [hardware-policy#1]."},
                {"bad: wrong number", "Every 3 years [hardware-policy#1]."},
                {"bad: wrong group", "Engineering staff get one every 3 years [hardware-policy#1]."},
                {"bad: invented fact", "Every 4 years, and you can upgrade to a MacBook Pro after 2 years [hardware-policy#1]."},
                {"bad: hedged", "It depends on your role; it may be 3 or 4 years [hardware-policy#1]."},
                {"bad: refusal", "I can't find that in the policies."},
        };
        double cost = 0;
        int agree = 0;
        for (String[] p : planted) {
            Verdict v = judge(q, ref, p[1]);
            cost += v.cost();
            boolean expected = p[0].equals("good");
            boolean ok = v.pass() == expected;
            agree += ok ? 1 : 0;
            System.out.printf("  %-20s judge: %s  %s%n", p[0], v.line(), ok ? "(agrees)" : "(DISAGREES)");
        }
        System.out.printf("  judge agreed on %d/%d | cost=$%.4f%n", agree, planted.length, cost);
    }
}
