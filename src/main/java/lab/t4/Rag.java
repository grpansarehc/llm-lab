package lab.t4;

import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static lab.common.Lab.*;

/**
 * Topic 4 - RAG basics: chunk, embed, retrieve, cite.
 * Run all:   mvn -q compile exec:java "-Dtopic=lab.t4.Rag"
 * Run one:   mvn -q compile exec:java "-Dtopic=lab.t4.Rag" "-Dexec.args=2"   (1-4)
 * Write what you observe in 04-rag/NOTES.md.
 *
 * Embeddings here are local TF-IDF vectors (word counts weighted by rarity), compared with cosine
 * similarity. Same pipeline as real RAG; a real system uses a neural embedding model
 * (for example Voyage) so that "notebook" and "laptop" land close together. Exp 3 shows that gap.
 */
public class Rag {

    // ---- The knowledge base: internal IT policies the model has never seen ----
    static final Map<String, String> DOCS = new LinkedHashMap<>();
    static {
        DOCS.put("hardware-policy",
                "Laptops are replaced every 3 years for engineering staff and every 4 years for all other staff. "
                + "A replacement before that needs approval from the department head and the IT manager. "
                + "Lost or stolen laptops must be reported to the service desk within 24 hours. "
                + "The employee pays 25 percent of the cost if a laptop is lost twice in 12 months. "
                + "Second monitors are approved for any employee on request; they arrive within 5 business days.");
        DOCS.put("access-policy",
                "Access to production systems needs a ticket approved by the system owner. "
                + "Admin rights on a laptop are granted for 7 days at most and are removed automatically. "
                + "Shared accounts are not allowed. Every user must sign in with their own account and MFA. "
                + "Access for leavers is removed on their last working day by 18:00.");
        DOCS.put("vpn-guide",
                "The VPN client must be version 5.2 or later; older clients drop the connection every few minutes. "
                + "If the VPN will not connect, first check the clock on the laptop, because a wrong time breaks sign-in. "
                + "The VPN is not needed for email, chat or the HR portal, which work over the internet.");
        DOCS.put("password-policy",
                "Passwords must be at least 14 characters long. Passwords expire only when a breach is suspected. "
                + "The service desk will never ask for your password, by phone, chat or email. "
                + "After 5 wrong attempts the account locks for 15 minutes.");
        DOCS.put("sla-policy",
                "P1 tickets: respond in 15 minutes and resolve in 4 hours, 24x7. "
                + "P2 tickets: respond in 1 hour and resolve in 8 business hours. "
                + "Business hours are Monday to Friday, 09:00 to 18:00. Company holidays do not count. "
                + "The SLA clock pauses while a ticket waits for the user to reply.");
        DOCS.put("travel-it",
                "Before travel abroad, request a loaner laptop at least 10 days ahead. "
                + "Company phones get a roaming plan automatically for trips longer than 3 days. "
                + "Do not connect to public Wi-Fi without the VPN.");
    }

    // ---- 1. Chunk: split each doc into pieces of about N words, on sentence boundaries ----
    public record Chunk(String id, String text) {}

    public static List<Chunk> chunk(int maxWords) {
        List<Chunk> out = new ArrayList<>();
        DOCS.forEach((doc, body) -> {
            int n = 1;
            StringBuilder cur = new StringBuilder();
            for (String s : body.split("(?<=\\.) ")) {
                if (cur.length() > 0 && words(cur + " " + s).size() > maxWords) {
                    out.add(new Chunk(doc + "#" + n++, cur.toString()));
                    cur.setLength(0);
                }
                if (cur.length() > 0) cur.append(' ');
                cur.append(s);
            }
            if (cur.length() > 0) out.add(new Chunk(doc + "#" + n, cur.toString()));
        });
        return out;
    }

    // ---- 2. Embed: TF-IDF vector per chunk ----
    static final Set<String> STOP = Set.of("the", "a", "an", "and", "or", "of", "to", "in", "on", "for", "is", "are",
            "be", "by", "it", "at", "if", "do", "not", "with", "their", "your", "my", "i", "how", "what", "when",
            "can", "does", "who", "which", "that", "this", "must", "will", "after", "before", "get", "need", "needs");

    static List<String> words(String s) {
        return Arrays.stream(s.toLowerCase().split("[^a-z0-9]+"))
                .filter(w -> !w.isBlank() && !STOP.contains(w))
                .map(w -> w.length() > 3 && w.endsWith("s") ? w.substring(0, w.length() - 1) : w) // crude plural strip
                .toList();
    }

    public static class Index {
        public final List<Chunk> chunks;
        final Map<String, Double> idf = new HashMap<>();
        final List<Map<String, Double>> vecs = new ArrayList<>();

        public Index(List<Chunk> chunks) {
            this.chunks = chunks;
            Map<String, Integer> df = new HashMap<>();
            chunks.forEach(c -> new HashSet<>(words(c.text())).forEach(w -> df.merge(w, 1, Integer::sum)));
            df.forEach((w, n) -> idf.put(w, Math.log((1.0 + chunks.size()) / (1.0 + n)) + 1));
            chunks.forEach(c -> vecs.add(embed(c.text())));
        }

        Map<String, Double> embed(String text) {
            Map<String, Double> v = new HashMap<>();
            words(text).forEach(w -> { if (idf.containsKey(w)) v.merge(w, idf.get(w), Double::sum); });
            return v;
        }

        // ---- 3. Retrieve: top-k chunks by cosine similarity ----
        public List<Map.Entry<Chunk, Double>> search(String query, int k) {
            Map<String, Double> q = embed(query);
            List<Map.Entry<Chunk, Double>> scored = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) scored.add(Map.entry(chunks.get(i), cosine(q, vecs.get(i))));
            scored.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
            // Drop zero-similarity chunks: sending unrelated text only costs tokens and invites wrong answers.
            return scored.stream().filter(e -> e.getValue() > 0).limit(k).toList();
        }
    }

    static double cosine(Map<String, Double> a, Map<String, Double> b) {
        double dot = 0, na = 0, nb = 0;
        for (var e : a.entrySet()) { dot += e.getValue() * b.getOrDefault(e.getKey(), 0.0); na += e.getValue() * e.getValue(); }
        for (double x : b.values()) nb += x * x;
        return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
    }

    // ---- 4. Generate with citations ----
    public static final String SYSTEM = "You answer IT policy questions for employees. Use only the sources given. "
            + "Cite every fact with the source id in square brackets, like [hardware-policy#1]. "
            + "If the sources do not contain the answer, say \"I can't find that in the policies.\" Do not guess. "
            + "Answer in at most 3 short sentences.";

    static String answer(String question, List<Map.Entry<Chunk, Double>> hits, String label) {
        StringBuilder ctx = new StringBuilder("<sources>\n");
        for (var h : hits) ctx.append("<source id=\"").append(h.getKey().id()).append("\">")
                .append(h.getKey().text()).append("</source>\n");
        ctx.append("</sources>\n\nQuestion: ").append(question);
        Message m = CLIENT.messages().create(MessageCreateParams.builder().model(MODEL).maxTokens(500L)
                .system(SYSTEM).addUserMessage(ctx.toString()).build());
        String out = text(m);
        System.out.println("  answer: " + out.replace("\n", "\n          "));
        checkCitations(out, hits);
        printUsage(label, m.usage());
        return out;
    }

    // Self-check: every cited id must be one of the retrieved chunks, or the model invented a source.
    static void checkCitations(String out, List<Map.Entry<Chunk, Double>> hits) {
        Set<String> given = hits.stream().map(h -> h.getKey().id()).collect(Collectors.toSet());
        List<String> cited = new ArrayList<>();
        Matcher mt = Pattern.compile("\\[([a-z-]+#\\d+)]").matcher(out);
        while (mt.find()) cited.add(mt.group(1));
        List<String> bad = cited.stream().filter(c -> !given.contains(c)).toList();
        System.out.println("  citations: " + (cited.isEmpty() ? "none" : String.join(", ", new LinkedHashSet<>(cited)))
                + (bad.isEmpty() ? "  (all in retrieved set)" : "  INVENTED: " + bad));
    }

    static void printHits(List<Map.Entry<Chunk, Double>> hits) {
        hits.forEach(h -> System.out.printf("  retrieved %-20s score=%.3f  \"%s\"%n", h.getKey().id(), h.getValue(),
                h.getKey().text().length() > 70 ? h.getKey().text().substring(0, 70) + "..." : h.getKey().text()));
    }

    public static void main(String[] args) {
        String only = args.length > 0 ? args[0] : null;
        if (only == null || only.equals("1")) noRag();
        if (only == null || only.equals("2")) basicRag();
        if (only == null || only.equals("3")) retrievalMiss();
        if (only == null || only.equals("4")) chunkSize();
    }

    static final String Q = "My laptop is 3 years old and I work in Finance. Can I get a new one, and what if I lose it twice?";

    // 1. Without retrieval the model cannot know our policy. Observe: generic answer or a guess.
    static void noRag() {
        System.out.println("\n## 1. No RAG (model alone)");
        System.out.println("  question: " + Q);
        Message m = CLIENT.messages().create(MessageCreateParams.builder().model(MODEL).maxTokens(500L)
                .system("You answer IT policy questions for employees of our company. Answer in at most 3 short sentences.")
                .addUserMessage(Q).build());
        System.out.println("  answer: " + text(m).replace("\n", "\n          "));
        printUsage("no-rag", m.usage());
    }

    // 2. Chunk -> embed -> retrieve top 3 -> answer with citations.
    static void basicRag() {
        System.out.println("\n## 2. RAG: chunk, embed, retrieve top 3, cite");
        Index idx = new Index(chunk(40));
        System.out.println("  chunks=" + idx.chunks.size() + " (max 40 words), vocabulary=" + idx.idf.size() + " words");
        System.out.println("  question: " + Q);
        var hits = idx.search(Q, 3);
        printHits(hits);
        answer(Q, hits, "rag");
    }

    // 3. Keyword embeddings miss synonyms. Observe the refusal, then fix it with an LLM query rewrite.
    static void retrievalMiss() {
        System.out.println("\n## 3. Retrieval miss (synonyms) and query rewrite");
        Index idx = new Index(chunk(40));
        String q = "How often do we get a new notebook computer?";
        System.out.println("  question: " + q);
        var hits = idx.search(q, 3);
        printHits(hits);
        answer(q, hits, "rag-miss");

        Message rw = CLIENT.messages().create(MessageCreateParams.builder().model(MODEL).maxTokens(100L)
                .system("Rewrite the user's question as a short search query of 4-8 keywords, using the words an "
                        + "IT policy document would use. Reply with the query only.")
                .addUserMessage(q).build());
        String q2 = text(rw).trim();
        printUsage("rewrite", rw.usage());
        System.out.println("  rewritten query: " + q2);
        var hits2 = idx.search(q2, 3);
        printHits(hits2);
        answer(q, hits2, "rag-rewrite");
    }

    // 4. Same question with small vs big chunks. Observe: retrieval precision and input tokens.
    static void chunkSize() {
        System.out.println("\n## 4. Chunk size: 20 words vs whole document");
        String q = "When is access removed for someone who is leaving?";
        System.out.println("  question: " + q);
        for (int size : new int[]{20, 1000}) {
            Index idx = new Index(chunk(size));
            System.out.println("  -- max " + size + " words per chunk: " + idx.chunks.size() + " chunks");
            var hits = idx.search(q, 3);
            printHits(hits);
            answer(q, hits, "chunks-" + size);
        }
    }
}
