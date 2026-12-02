package lab.t2;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StructuredMessage;
import com.anthropic.models.messages.ThinkingConfigAdaptive;

import java.util.List;

import static lab.common.Lab.*;

/**
 * Topic 2 - Prompt engineering.
 * Run all:   mvn -q compile exec:java "-Dtopic=lab.t2.Prompting"
 * Run one:   mvn -q compile exec:java "-Dtopic=lab.t2.Prompting" "-Dexec.args=3"   (1-7)
 * Write what you observe in 02-prompting/NOTES.md.
 */
public class Prompting {

    static final String TICKET = """
            Hi, since this morning nobody on the 3rd floor can print. The printer shows
            'offline' on our laptops but the screen on the printer itself looks normal.
            We have a client contract to print and sign by 4pm today. - Priya, Finance""";

    public static void main(String[] args) {
        String only = args.length > 0 ? args[0] : null;
        if (only == null || only.equals("1")) vagueVsSpecific();
        if (only == null || only.equals("2")) zeroVsFewShot();
        if (only == null || only.equals("3")) structuredOutput();
        if (only == null || only.equals("4")) allowIDontKnow();
        if (only == null || only.equals("5")) stepByStep();
        if (only == null || only.equals("6")) chaining();
        if (only == null || only.equals("7")) longDocPlacement();
    }

    static Message ask(String system, String user) {
        MessageCreateParams.Builder b = MessageCreateParams.builder().model(MODEL).maxTokens(2000L).addUserMessage(user);
        if (system != null) b.system(system);
        return CLIENT.messages().create(b.build());
    }

    // 1. Vague vs specific instructions.
    //    Observe: a specific prompt (audience, length, format) gives a usable, shorter, cheaper answer.
    static void vagueVsSpecific() {
        System.out.println("\n## 1. Vague vs specific");
        for (String prompt : List.of(
                "Summarize this ticket:\n" + TICKET,
                """
                You are triaging tickets for an IT service desk. Summarize the ticket below for the
                assigned engineer in exactly 3 bullet points: the problem, the scope (who is affected),
                and the deadline. No greeting, no advice.

                <ticket>
                %s
                </ticket>""".formatted(TICKET))) {
            Message res = ask(null, prompt);
            System.out.println("\n> prompt starts: " + prompt.lines().findFirst().orElse("") + "\n" + text(res));
            printUsage("summary", res.usage());
        }
    }

    // 2. Zero-shot vs few-shot classification.
    //    Observe: without examples the labels drift in format; with examples they match exactly.
    static void zeroVsFewShot() {
        System.out.println("\n## 2. Zero-shot vs few-shot");
        List<String> tickets = List.of(
                "Payroll system is down for the whole company on salary day.",
                "Can I get a second monitor for my desk?",
                "Outlook is slow when I open large attachments.",
                "The VPN drops every 10 minutes for the sales team working from home.");
        String zeroShot = "Classify the priority of this IT ticket.";
        String fewShot = """
                Classify the priority of an IT ticket. Reply with the label only.

                <examples>
                Ticket: Website checkout is failing for all customers. -> P1
                Ticket: Email is down for one department. -> P2
                Ticket: One user's laptop fan is noisy. -> P3
                Ticket: Request for a new mouse. -> P4
                </examples>""";
        for (String system : List.of(zeroShot, fewShot)) {
            System.out.println("\n> " + (system == zeroShot ? "zero-shot" : "few-shot"));
            for (String t : tickets) {
                Message res = ask(system, t);
                System.out.printf("  %-70s => %s%n", t, text(res).replace("\n", " ").strip());
            }
        }
    }

    // 3. Structured output: the API guarantees JSON matching a Java type.
    //    Observe: you get a typed object, not text you have to parse and hope is valid.
    public record TicketInfo(String category, String priority, String affectedService,
                             int peopleAffected, String deadline, String oneLineSummary) {}

    static void structuredOutput() {
        System.out.println("\n## 3. Structured output (JSON -> Java record)");
        StructuredMessage<TicketInfo> res = CLIENT.messages().create(MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(2000L)
                .outputConfig(TicketInfo.class)
                .system("Extract ticket fields. priority is one of P1, P2, P3, P4. "
                        + "peopleAffected is your best estimate, 0 if unknown.")
                .addUserMessage(TICKET)
                .build());
        System.out.println("  stop_reason: " + res.stopReason().map(Object::toString).orElse("?"));
        res.content().stream().flatMap(b -> b.text().stream()).forEach(b -> {
            TicketInfo info = b.text();
            System.out.println("  " + info);
            System.out.println("  typed access -> priority=" + info.priority() + ", deadline=" + info.deadline());
        });
        printUsage("structured", res.usage());
    }

    // 4. Permission to say "I don't know" + grounding in provided context.
    //    Observe: without context the model guesses; with context + permission it answers only what it can support.
    static void allowIDontKnow() {
        System.out.println("\n## 4. Allow \"I don't know\"");
        String grounded = """
                Answer only from the policy below. If the policy does not contain the answer,
                reply exactly: "I don't know - not in the policy."

                <policy>
                P1: respond in 15 minutes, resolve in 4 hours, 24x7.
                P3: respond in 8 business hours, resolve in 5 business days.
                </policy>""";
        for (String q : List.of("What is our resolution SLA for P1 tickets?",
                                "What is our resolution SLA for P2 tickets?")) {
            for (String system : new String[]{null, grounded}) {
                Message res = ask(system, q);
                System.out.printf("%n> %s [%s]%n%s%n", q, system == null ? "no context" : "grounded", text(res));
                printUsage("answer", res.usage());
            }
        }
    }

    // 5. Reasoning before the answer. Asking for reasoning inside <thinking> tags in the prompt was
    //    refused (stop_reason refusal, category reasoning_extraction), so B uses the API's own
    //    adaptive thinking instead.
    //    Observe: same answer; thinking adds tokens but gives a checkable summary of the work.
    static void stepByStep() {
        System.out.println("\n## 5. Answer only vs adaptive thinking");
        String problem = """
                A P3 ticket was opened on Friday 27 Nov 2026 at 16:30.
                SLA: resolve within 5 business days. Business hours are Mon-Fri 09:00-18:00.
                Monday 30 Nov 2026 is a company holiday. The clock only runs in business hours.
                When is the resolution deadline (day, date, time)?""";
        String system = "Reply with only the deadline, nothing else.";

        Message plain = ask(system, problem);
        System.out.printf("%n> [answer only]%n%s%n", text(plain));
        printUsage("deadline", plain.usage());

        Message thought = CLIENT.messages().create(MessageCreateParams.builder()
                .model(MODEL).maxTokens(4000L).system(system).addUserMessage(problem)
                .thinking(ThinkingConfigAdaptive.builder().display(ThinkingConfigAdaptive.Display.SUMMARIZED).build())
                .build());
        thought.content().forEach(b -> b.thinking().ifPresent(t -> System.out.println("\n> [thinking summary]\n" + t.thinking())));
        System.out.printf("%n> [answer with thinking]%n%s%n", text(thought));
        printUsage("deadline", thought.usage());
    }

    // 6. Prompt chaining: one big prompt vs three small calls (extract -> draft -> review).
    //    Observe: each step is simple and checkable; the review step catches rule breaks.
    static void chaining() {
        System.out.println("\n## 6. One prompt vs a chain of 3");
        String rules = "Rules for replies: never promise a fix time, never ask for a password, max 80 words.";
        Message one = ask(rules, "Read this ticket and write the reply to the user.\n<ticket>\n" + TICKET + "\n</ticket>");
        System.out.println("\n> [single call]\n" + text(one));
        printUsage("single", one.usage());

        Message facts = ask("List the facts in this ticket as short bullets: problem, who, deadline, what the user already observed. Facts only.",
                "<ticket>\n" + TICKET + "\n</ticket>");
        System.out.println("\n> [chain step 1: extract]\n" + text(facts));
        printUsage("extract", facts.usage());

        Message draft = ask(rules + " Write the reply to the user using only these facts.",
                "<facts>\n" + text(facts) + "\n</facts>");
        System.out.println("\n> [chain step 2: draft]\n" + text(draft));
        printUsage("draft", draft.usage());

        Message review = ask("Check the reply against the rules. List each rule as PASS or FAIL with a reason. "
                        + "Then output the corrected reply inside <final> tags.",
                "<rules>\n" + rules + "\n</rules>\n<reply>\n" + text(draft) + "\n</reply>");
        System.out.println("\n> [chain step 3: review]\n" + text(review));
        printUsage("review", review.usage());
    }

    // 7. Long document: question before vs after the document, plus quote-first.
    //    Observe: the answer hides in a late amendment that overrides an early clause.
    static void longDocPlacement() {
        System.out.println("\n## 7. Long document: question first vs document first");
        StringBuilder doc = new StringBuilder();
        String[] topics = {"VPN access", "printer queues", "guest Wi-Fi", "password resets", "mailbox size",
                "software requests", "mobile devices", "backup retention", "meeting rooms", "USB storage"};
        for (int i = 1; i <= 200; i++) {
            if (i == 37) {
                doc.append("Clause 37. Laptop replacement: company laptops are replaced every 3 years.\n");
            } else if (i == 183) {
                doc.append("Clause 183. Amendment to clause 37, effective Jan 2026: laptops for non-engineering staff "
                        + "are replaced every 4 years. Engineering stays at 3 years.\n");
            } else {
                String t = topics[i % topics.length];
                doc.append("Clause ").append(i).append(". ").append(t)
                        .append(": requests go through the service portal and are reviewed within ")
                        .append(1 + i % 5).append(" business days by the ").append(t).append(" owner.\n");
            }
        }
        String question = "How often are laptops replaced for someone in the Finance team?";
        String policy = "<policy>\n" + doc + "</policy>";

        Message first = ask(null, question + "\n\n" + policy);
        System.out.println("\n> [question first, then document]\n" + text(first));
        printUsage("q-first", first.usage());

        Message last = ask(null, policy + "\n\n" + question);
        System.out.println("\n> [document first, then question]\n" + text(last));
        printUsage("doc-first", last.usage());

        Message quotes = ask(null, policy + "\n\n" + question
                + "\nFirst copy the clauses that matter into <quotes> tags. Then answer inside <answer> tags.");
        System.out.println("\n> [document first + quote first]\n" + text(quotes));
        printUsage("quote-first", quotes.usage());
    }
}
