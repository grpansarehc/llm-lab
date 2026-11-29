package lab.common;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.Usage;

import java.util.stream.Collectors;

/** Shared client + helpers for every topic. */
public final class Lab {
    private Lab() {}

    /** Reads ANTHROPIC_API_KEY from the environment. Never hardcode keys. */
    public static final AnthropicClient CLIENT = AnthropicOkHttpClient.fromEnv();

    public static final String MODEL =
            System.getenv().getOrDefault("LLM_LAB_MODEL", "claude-opus-5-5");

    // USD per 1M tokens for claude-opus-5-5 (update if you change MODEL).
    private static final double PRICE_IN = 4.0, PRICE_OUT = 20.0;

    public static double costUsd(Usage u) {
        return (u.inputTokens() * PRICE_IN + u.outputTokens() * PRICE_OUT) / 1_000_000;
    }

    public static void printUsage(String label, Usage u) {
        System.out.printf("  [%s] in=%d out=%d cost=$%.5f%n",
                label, u.inputTokens(), u.outputTokens(), costUsd(u));
    }

    /** Joins all text blocks of a response. Warns if the model declined. */
    public static String text(Message m) {
        m.stopReason().ifPresent(r -> {
            if ("refusal".equals(r.toString())) {
                System.out.println("  (refused: " + m.stopDetails().map(Object::toString).orElse("?") + ")");
            }
        });
        return m.content().stream()
                .flatMap(b -> b.text().stream())
                .map(t -> t.text())
                .collect(Collectors.joining());
    }
}
