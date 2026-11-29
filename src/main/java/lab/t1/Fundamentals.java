package lab.t1;

import com.anthropic.core.http.StreamResponse;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCountTokensParams;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.RawMessageStreamEvent;

import java.util.List;

import static lab.common.Lab.*;

/**
 * Topic 1 - LLM fundamentals.
 * Run all:   mvn -q compile exec:java
 * Run one:   mvn -q compile exec:java -Dexec.args=5
 * Each experiment prints token usage + cost. Write what you observe in 01-fundamentals/NOTES.md.
 */
public class Fundamentals {

    public static void main(String[] args) {
        String only = args.length > 0 ? args[0] : null;
        if (only == null || only.equals("1")) basicRequest();
        if (only == null || only.equals("2")) systemPrompts();
        if (only == null || only.equals("3")) multiTurn();
        if (only == null || only.equals("4")) maxTokensCutOff();
        if (only == null || only.equals("5")) effort();
        if (only == null || only.equals("6")) streaming();
        if (only == null || only.equals("7")) tokenCounting();
    }

    // 1. The simplest call: one user message in, one assistant message out.
    //    Observe: the API is stateless; usage tells you exactly what you paid for.
    static void basicRequest() {
        System.out.println("\n## 1. Basic request");
        Message res = CLIENT.messages().create(MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(1000L)
                .addUserMessage("Explain what a token is in one paragraph.")
                .build());
        System.out.println(text(res));
        printUsage("basic", res.usage());
    }

    // 2. System prompt: same question, different persona/constraints.
    //    Observe: how much the system prompt changes length, tone and output tokens (= cost).
    static void systemPrompts() {
        System.out.println("\n## 2. System prompt");
        for (String system : List.of(
                "You are a helpful assistant.",
                "You explain things to a 10-year-old in at most 2 sentences.",
                "You are a senior ML engineer. Answer precisely, mention tradeoffs.")) {
            Message res = CLIENT.messages().create(MessageCreateParams.builder()
                    .model(MODEL)
                    .maxTokens(1000L)
                    .system(system)
                    .addUserMessage("What is a context window?")
                    .build());
            System.out.println("\n> system: " + system + "\n" + text(res));
            printUsage("system", res.usage());
        }
    }

    // 3. Multi-turn: the model only "remembers" what you send back.
    //    Observe: input tokens grow every turn because the whole history is resent.
    static void multiTurn() {
        System.out.println("\n## 3. Multi-turn memory");
        MessageCreateParams.Builder history = MessageCreateParams.builder().model(MODEL).maxTokens(300L);
        for (String turn : List.of("My name is Sam and I work on ITSM.", "What do I work on?", "And my name?")) {
            history.addUserMessage(turn);
            Message res = CLIENT.messages().create(history.build());
            String reply = text(res);
            history.addAssistantMessage(reply);
            System.out.println("user: " + turn + "\nassistant: " + reply);
            printUsage("turn", res.usage());
        }
    }

    // 4. max_tokens truncation: the model gets cut off mid-answer.
    //    Observe: stop_reason becomes "max_tokens" - always check it in real apps.
    static void maxTokensCutOff() {
        System.out.println("\n## 4. max_tokens cut-off");
        Message res = CLIENT.messages().create(MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(30L)
                .addUserMessage("List 10 uses of LLMs in IT service management.")
                .build());
        System.out.println(text(res));
        System.out.println("  stop_reason: " + res.stopReason().map(Object::toString).orElse("?"));
        printUsage("truncated", res.usage());
    }

    // 5. Effort: newer models think before answering; effort controls how much.
    //    (temperature/top_p are no longer accepted on current models - effort is the knob.)
    //    Observe: output tokens, latency and answer quality at low vs high.
    static void effort() {
        System.out.println("\n## 5. Effort low vs high");
        String puzzle = "A ticket SLA is 8 business hours (9am-5pm, Mon-Fri). "
                + "A ticket is opened Friday 3:30pm. When is it due?";
        for (OutputConfig.Effort effort : List.of(OutputConfig.Effort.LOW, OutputConfig.Effort.HIGH)) {
            long t0 = System.currentTimeMillis();
            Message res = CLIENT.messages().create(MessageCreateParams.builder()
                    .model(MODEL)
                    .maxTokens(16000L)
                    .outputConfig(OutputConfig.builder().effort(effort).build())
                    .addUserMessage(puzzle)
                    .build());
            System.out.printf("%n> effort=%s (%d ms)%n%s%n", effort, System.currentTimeMillis() - t0, text(res));
            printUsage(effort.toString(), res.usage());
        }
    }

    // 6. Streaming: tokens arrive as they are generated - what chat UIs use.
    //    Observe: time-to-first-token vs total time.
    static void streaming() {
        System.out.println("\n## 6. Streaming");
        long t0 = System.currentTimeMillis();
        long[] first = {0};
        MessageCreateParams params = MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(2000L)
                .addUserMessage("Write a 5-line haiku sequence about on-call nights.")
                .build();
        try (StreamResponse<RawMessageStreamEvent> stream = CLIENT.messages().createStreaming(params)) {
            stream.stream()
                    .flatMap(e -> e.contentBlockDelta().stream())
                    .flatMap(d -> d.delta().text().stream())
                    .forEach(t -> {
                        if (first[0] == 0) first[0] = System.currentTimeMillis() - t0;
                        System.out.print(t.text());
                    });
        }
        System.out.printf("%n  first token %d ms, total %d ms%n", first[0], System.currentTimeMillis() - t0);
    }

    // 7. Counting tokens before sending (free) - useful for budgeting long inputs.
    //    Observe: chars vs tokens for English vs Hindi.
    static void tokenCounting() {
        System.out.println("\n## 7. Token counting");
        for (String s : List.of("Hello", "Hello ".repeat(100), "नमस्ते, आप कैसे हैं?")) {
            long tokens = CLIENT.messages().countTokens(MessageCountTokensParams.builder()
                    .model(MODEL)
                    .addUserMessage(s)
                    .build()).inputTokens();
            System.out.printf("  \"%s\"... chars=%d tokens=%d%n",
                    s.substring(0, Math.min(30, s.length())), s.length(), tokens);
        }
    }
}
