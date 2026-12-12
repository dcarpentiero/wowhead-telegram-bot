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

    static final String FEED = "https://www.wowhead.com/news/rss/retail";
    static final Path SEEN_FILE = Path.of("seen.txt");
    static final int MAX_SEEN = 300;

    record Article(String title, String link) {}

    public static void main(String[] args) throws Exception {
        String token = System.getenv("TELEGRAM_TOKEN");
        String chatId = System.getenv("TELEGRAM_CHAT_ID");
        if (token == null || chatId == null) {
            throw new IllegalStateException("Mancano TELEGRAM_TOKEN o TELEGRAM_CHAT_ID");
        }

        HttpClient http = HttpClient.newHttpClient();
        List<Article> articles = readFeed(http); // dal più recente al più vecchio

        boolean firstRun = !Files.exists(SEEN_FILE);
        Set<String> seen = new LinkedHashSet<>();
        if (!firstRun) {
            seen.addAll(Files.readAllLines(SEEN_FILE));
        }

        // Prima esecuzione: segna tutto come già visto, senza inviare nulla
        if (firstRun) {
            for (Article a : articles) seen.add(a.link());
            save(seen);
            System.out.println("Prima esecuzione: " + articles.size() + " articoli segnati come visti.");
            return;
        }

        List<Article> fresh = new ArrayList<>();
        for (Article a : articles) {
            if (!seen.contains(a.link())) fresh.add(a);
        }
        Collections.reverse(fresh); // invia dal più vecchio al più nuovo

        try {
            for (Article a : fresh) {
                send(http, token, chatId, a);
                seen.add(a.link());
                System.out.println("Inviato: " + a.title());
            }
        } finally {
            save(seen); // salva anche se un invio fallisce a metà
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
        Document doc = f.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(res.body()));

        List<Article> out = new ArrayList<>();
        NodeList items = doc.getElementsByTagName("item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            String title = text(item, "title");
            String link = text(item, "link");
            if (!title.isBlank() && !link.isBlank()) out.add(new Article(title, link));
        }
        return out;
    }

    static String text(Element parent, String tag) {
        NodeList nl = parent.getElementsByTagName(tag);
        return nl.getLength() == 0 ? "" : nl.item(0).getTextContent().trim();
    }

    static void send(HttpClient http, String token, String chatId, Article a) throws Exception {
        String text = "<b>" + escape(a.title()) + "</b>\n" + a.link();
        String body = "chat_id=" + enc(chatId)
                + "&parse_mode=HTML"
                + "&text=" + enc(text);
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
        Files.write(SEEN_FILE, all);
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}