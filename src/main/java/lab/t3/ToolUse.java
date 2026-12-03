package lab.t3;

import com.anthropic.core.JsonValue;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.Tool;
import com.anthropic.models.messages.ToolResultBlockParam;
import com.anthropic.models.messages.ToolUseBlock;
import com.fasterxml.jackson.core.type.TypeReference;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static lab.common.Lab.*;

/**
 * Topic 3 - Tool use (function calling) and the agent loop.
 * Run all:   mvn -q compile exec:java "-Dtopic=lab.t3.ToolUse"
 * Run one:   mvn -q compile exec:java "-Dtopic=lab.t3.ToolUse" "-Dexec.args=2"   (1-4)
 * Write what you observe in 03-tool-use/NOTES.md.
 *
 * The model never runs code. It replies with stop_reason=tool_use and a tool_use block
 * (name + JSON input). Our code runs the tool and sends back a tool_result. Repeat until end_turn.
 */
public class ToolUse {

    // ---- Fake service-desk data (stands in for a real ITSM API) ----
    static final Map<String, String> TICKETS = Map.of(
            "INC-1042", "{\"id\":\"INC-1042\",\"title\":\"3rd floor printer shows offline on laptops\","
                    + "\"priority\":\"P2\",\"status\":\"In Progress\",\"assignee\":\"Network team\","
                    + "\"opened\":\"2026-12-01T09:10\"}",
            "INC-1043", "{\"id\":\"INC-1043\",\"title\":\"Request for a second monitor\","
                    + "\"priority\":\"P4\",\"status\":\"New\",\"assignee\":null,\"opened\":\"2026-12-01T11:00\"}");
    static final Map<String, String> SLA = Map.of(
            "P1", "respond 15 min, resolve 4 hours, 24x7",
            "P2", "respond 1 hour, resolve 8 business hours (Mon-Fri 09:00-18:00)",
            "P3", "respond 8 business hours, resolve 5 business days",
            "P4", "respond 2 business days, resolve 10 business days");
    static final List<String> KB = List.of(
            "KB-311 Printer shows 'offline' but its own screen is normal: the printer got a new IP from DHCP. "
                    + "Fix: re-add the printer by its current IP, or reserve its IP in DHCP.",
            "KB-120 VPN drops every few minutes: update the VPN client to 5.2 or later.",
            "KB-207 Outlook slow with large attachments: turn off cached mode for shared mailboxes.");

    // ---- Tool definitions sent to the model (name + description + JSON schema) ----
    public static Tool tool(String name, String description, String param, String paramDesc) {
        return Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(Tool.InputSchema.builder()
                        .properties(Tool.InputSchema.Properties.builder()
                                .putAdditionalProperty(param, JsonValue.from(Map.of("type", "string", "description", paramDesc)))
                                .build())
                        .addRequired(param)
                        .build())
                .build();
    }

    static final List<Tool> TOOLS = List.of(
            tool("lookup_ticket", "Get one service-desk ticket by its ID: title, priority, status, assignee, opened time.",
                    "ticket_id", "Ticket ID, for example INC-1042"),
            tool("get_sla", "Get the SLA (response and resolution targets) for a priority level.",
                    "priority", "One of P1, P2, P3, P4"),
            tool("search_kb", "Search knowledge-base articles for known fixes. Returns matching article text.",
                    "query", "A few keywords describing the problem"));

    // ---- Our side: actually run a tool. Returns {result, isError}. ----
    static String[] runTool(String name, Map<String, Object> input) {
        String arg = String.valueOf(input.values().iterator().next());
        return switch (name) {
            case "lookup_ticket" -> TICKETS.containsKey(arg)
                    ? new String[]{TICKETS.get(arg), "false"}
                    : new String[]{"No ticket found with ID " + arg, "true"};
            case "get_sla" -> SLA.containsKey(arg)
                    ? new String[]{SLA.get(arg), "false"}
                    : new String[]{"Unknown priority " + arg, "true"};
            case "search_kb" -> {
                List<String> hits = KB.stream().filter(a -> java.util.Arrays.stream(arg.toLowerCase().split("\\W+"))
                        .filter(w -> w.length() > 3).anyMatch(a.toLowerCase()::contains)).toList();
                yield new String[]{hits.isEmpty() ? "No articles found." : String.join("\n", hits), "false"};
            }
            default -> new String[]{"Unknown tool " + name, "true"};
        };
    }

    // ---- The agent loop ----
    static Message agent(String system, String question, List<Tool> tools, int maxSteps) {
        MessageCreateParams.Builder b = MessageCreateParams.builder().model(MODEL).maxTokens(2000L).addUserMessage(question);
        if (system != null) b.system(system);
        tools.forEach(b::addTool);
        double cost = 0;
        long in = 0, out = 0;
        for (int step = 1; step <= maxSteps; step++) {
            Message res = CLIENT.messages().create(b.build());
            in += res.usage().inputTokens(); out += res.usage().outputTokens(); cost += costUsd(res.usage());
            String stop = res.stopReason().map(Object::toString).orElse("?");
            System.out.printf("  [call %d] stop_reason=%s in=%d out=%d%n", step, stop,
                    res.usage().inputTokens(), res.usage().outputTokens());
            String said = text(res);
            if (!said.isBlank()) System.out.println("    model says: " + said.replace("\n", "\n    "));

            if (!res.stopReason().map(StopReason.TOOL_USE::equals).orElse(false)) {
                System.out.printf("  TOTAL calls=%d in=%d out=%d cost=$%.5f%n", step, in, out, cost);
                return res;
            }
            b.addMessage(res); // the assistant turn, including its tool_use blocks
            List<ContentBlockParam> results = new ArrayList<>();
            for (ToolUseBlock tu : res.content().stream().flatMap(c -> c.toolUse().stream()).toList()) {
                Map<String, Object> input = tu._input().convert(new TypeReference<Map<String, Object>>() {});
                String[] r = runTool(tu.name(), input);
                System.out.printf("    tool_use  %s %s%n    tool_result%s %s%n", tu.name(), input,
                        r[1].equals("true") ? " (is_error)" : "", r[0]);
                results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                        .toolUseId(tu.id()).content(r[0]).isError(Boolean.parseBoolean(r[1])).build()));
            }
            b.addUserMessageOfContentBlockParams(results);
        }
        System.out.println("  STOPPED: hit maxSteps=" + maxSteps);
        return null;
    }

    static final String SYSTEM = "You help service-desk engineers. Use the tools to look up facts; never guess ticket data. "
            + "The current time is 2026-12-01 15:00 (Tuesday). Answer in at most 4 short lines.";

    public static void main(String[] args) {
        String only = args.length > 0 ? args[0] : null;
        if (only == null || only.equals("1")) singleTool();
        if (only == null || only.equals("2")) multiStep();
        if (only == null || only.equals("3")) toolError();
        if (only == null || only.equals("4")) badDescriptions();
    }

    // 1. One question, one tool. Observe the round trip: tool_use -> our code -> tool_result -> answer.
    static void singleTool() {
        System.out.println("\n## 1. Single tool call");
        agent(SYSTEM, "Who is working on INC-1042 and what is its status?", TOOLS, 5);
    }

    // 2. A question that needs all three tools. Observe the model chain them on its own.
    static void multiStep() {
        System.out.println("\n## 2. Agent loop with 3 tools");
        agent(SYSTEM, "How long until INC-1042 breaches its resolution SLA, and what fix should the engineer try?", TOOLS, 8);
    }

    // 3. The tool fails. Observe: with is_error the model reports the problem instead of inventing data.
    static void toolError() {
        System.out.println("\n## 3. Tool returns an error");
        agent(SYSTEM, "What is the priority of INC-9999?", TOOLS, 5);
    }

    // 4. Same tools, vague names and descriptions. Observe: does the model still pick the right tool?
    static void badDescriptions() {
        System.out.println("\n## 4. Vague tool descriptions");
        List<Tool> vague = List.of(
                tool("tool_a", "Gets data.", "x", "input"),
                tool("tool_b", "Gets data.", "x", "input"),
                tool("tool_c", "Gets data.", "x", "input"));
        // Map the vague names back to the real tools so the loop can still run them.
        agentVague(vague);
    }

    static void agentVague(List<Tool> vague) {
        // tool_a = lookup_ticket, tool_b = get_sla, tool_c = search_kb (the model is not told this)
        MessageCreateParams.Builder b = MessageCreateParams.builder().model(MODEL).maxTokens(2000L)
                .system(SYSTEM).addUserMessage("How long until INC-1042 breaches its resolution SLA?");
        vague.forEach(b::addTool);
        double cost = 0;
        for (int step = 1; step <= 6; step++) {
            Message res = CLIENT.messages().create(b.build());
            cost += costUsd(res.usage());
            System.out.printf("  [call %d] stop_reason=%s in=%d out=%d%n", step,
                    res.stopReason().map(Object::toString).orElse("?"), res.usage().inputTokens(), res.usage().outputTokens());
            String said = text(res);
            if (!said.isBlank()) System.out.println("    model says: " + said.replace("\n", "\n    "));
            if (!res.stopReason().map(StopReason.TOOL_USE::equals).orElse(false)) {
                System.out.printf("  TOTAL calls=%d cost=$%.5f%n", step, cost);
                return;
            }
            b.addMessage(res);
            List<ContentBlockParam> results = new ArrayList<>();
            for (ToolUseBlock tu : res.content().stream().flatMap(c -> c.toolUse().stream()).toList()) {
                Map<String, Object> input = tu._input().convert(new TypeReference<Map<String, Object>>() {});
                String real = switch (tu.name()) {
                    case "tool_a" -> "lookup_ticket";
                    case "tool_b" -> "get_sla";
                    default -> "search_kb";
                };
                String[] r = runTool(real, input);
                System.out.printf("    tool_use  %s (really %s) %s%n    tool_result%s %s%n", tu.name(), real, input,
                        r[1].equals("true") ? " (is_error)" : "", r[0]);
                results.add(ContentBlockParam.ofToolResult(ToolResultBlockParam.builder()
                        .toolUseId(tu.id()).content(r[0]).isError(Boolean.parseBoolean(r[1])).build()));
            }
            b.addUserMessageOfContentBlockParams(results);
        }
        System.out.println("  STOPPED: hit 6 calls");
    }
}
