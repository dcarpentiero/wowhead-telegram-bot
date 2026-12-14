import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public class WowheadBot {

    static final String FEED = "https://www.wowhead.com/news/rss/all";
    static final Path SEEN_FILE = Path.of("seen.txt");
    // Prima riga di seen.txt: se manca (file vecchio, feed diverso) la prima esecuzione e' silenziosa
    static final String MARKER = "#feed=all";
    static final int MAX_SEEN = 500;

    record Article(String title, String link, List<String> tags) {}

    public static void main(String[] args) throws Exception {
        String token = System.getenv("TELEGRAM_TOKEN");
        String chatId = System.getenv("TELEGRAM_CHAT_ID");
        if (token == null || chatId == null) {
            throw new IllegalStateException("Mancano TELEGRAM_TOKEN o TELEGRAM_CHAT_ID");
        }

        HttpClient http = HttpClient.newHttpClient();
        List<Article> articles = readFeed(http); // dal piu' recente al piu' vecchio

        Set<String> seen = new LinkedHashSet<>();
        boolean migrated = false;
        if (Files.exists(SEEN_FILE)) {
            List<String> lines = Files.readAllLines(SEEN_FILE);
            migrated = !lines.isEmpty() && lines.get(0).equals(MARKER);
            if (migrated) {
                for (String l : lines) {
                    if (!l.isBlank() && !l.equals(MARKER)) seen.add(l);
                }
            }
        }

        // Prima esecuzione (o file di un altro feed): segna tutto come visto, senza inviare nulla
        if (!migrated) {
            for (Article a : articles) seen.add(a.link());
            save(seen);
            System.out.println("Prima esecuzione: " + articles.size() + " articoli segnati come visti.");
            return;
        }

        List<Article> fresh = new ArrayList<>();
        for (Article a : articles) {
            if (!seen.contains(a.link())) fresh.add(a);
        }
        Collections.reverse(fresh); // invia dal piu' vecchio al piu' nuovo

        try {
            for (int i = 0; i < fresh.size(); i++) {
                Article a = fresh.get(i);
                send(http, token, chatId, a);
                seen.add(a.link());
                System.out.println("Inviato: " + a.title());
                if (i < fresh.size() - 1) Thread.sleep(1100); // evita i limiti di Telegram
            }
        } finally {
            save(seen); // salva anche se un invio fallisce a meta'
        }
    }

    static List<Article> readFeed(HttpClient http) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(FEED))
                .header("User-Agent", "Mozilla/5.0 (wowhead-telegram-bot)")
                .build();
        HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        if (res.statusCode() != 200) {
            throw new IllegalStateException("Feed RSS: HTTP " + res.statusCode());
        }

        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setExpandEntityReferences(false);
        Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(res.body()));

        List<Article> out = new ArrayList<>();
        NodeList items = doc.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            String title = text(item, "title");
            String link = text(item, "link");
            if (title.isBlank() || link.isBlank()) continue;

            List<String> tags = new ArrayList<>();
            NodeList cats = item.getElementsByTagName("category");
            for (int c = 0; c < cats.getLength(); c++) {
                String t = cats.item(c).getTextContent().trim();
                if (!t.isEmpty()) tags.add(t);
            }
            out.add(new Article(title, link, tags));
        }
        return out;
    }

    static String text(Element parent, String tag) {
        NodeList nl = parent.getElementsByTagName(tag);
        return nl.getLength() == 0 ? "" : nl.item(0).getTextContent().trim();
    }

    // Etichette come hashtag: in Telegram basta toccarle per filtrare (#Forever, #Live, #PTR...)
    static String buildText(Article a) {
        Set<String> hashtags = new LinkedHashSet<>();
        for (String t : a.tags()) {
            String clean = t.replaceAll("[^\\p{L}\\p{N}_]", "");
            if (!clean.isEmpty()) hashtags.add("#" + clean);
        }
        StringBuilder sb = new StringBuilder();
        if (!hashtags.isEmpty()) sb.append(String.join(" ", hashtags)).append("\n");
        sb.append("<b>").append(escape(a.title())).append("</b>\n").append(a.link());
        return sb.toString();
    }

    static void send(HttpClient http, String token, String chatId, Article a) throws Exception {
        String body = "chat_id=" + enc(chatId)
                + "&parse_mode=HTML"
                + "&text=" + enc(buildText(a));
        HttpRequest req = HttpRequest.newBuilder(
                        URI.create("https://api.telegram.org/bot" + token + "/sendMessage"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new IllegalStateException("Telegram: HTTP " + res.statusCode() + " " + res.body());
        }
    }

    static void save(Set<String> seen) throws Exception {
        List<String> all = new ArrayList<>(seen);
        if (all.size() > MAX_SEEN) all = all.subList(all.size() - MAX_SEEN, all.size());
        List<String> lines = new ArrayList<>();
        lines.add(MARKER);
        lines.addAll(all);
        Files.write(SEEN_FILE, lines);
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
