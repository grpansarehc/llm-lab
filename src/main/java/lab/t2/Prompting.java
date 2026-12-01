package lab.t2;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StructuredMessage;

import java.util.List;

import static lab.common.Lab.*;

/**
 * Topic 2 - Prompt engineering.
 * Run all:   mvn -q compile exec:java "-Dtopic=lab.t2.Prompting"
 * Run one:   mvn -q compile exec:java "-Dtopic=lab.t2.Prompting" "-Dexec.args=3"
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
}
