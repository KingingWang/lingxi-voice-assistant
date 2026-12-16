package app.lingxi.assistant.info;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import java.io.IOException;
import java.io.StringReader;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import app.lingxi.assistant.llm.CancelToken;

/** China News Network RSS reader returning only a few recent headlines. */
public final class NewsService {
    static final long CACHE_MS = TimeUnit.MINUTES.toMillis(10);
    private static final int MAX_ITEMS = 5;
    private static final String BASE = "https://www.chinanews.com.cn/rss/";
    private static final Map<String, String> FEEDS = new LinkedHashMap<>();
    private static final Map<String, String> LABELS = new LinkedHashMap<>();

    static {
        FEEDS.put("latest", "scroll-news.xml");
        FEEDS.put("important", "importnews.xml");
        FEEDS.put("society", "society.xml");
        FEEDS.put("finance", "finance.xml");
        FEEDS.put("world", "world.xml");
        LABELS.put("latest", "最近新闻");
        LABELS.put("important", "重要新闻");
        LABELS.put("society", "社会新闻");
        LABELS.put("finance", "财经新闻");
        LABELS.put("world", "国际新闻");
    }

    private static final class Cached {
        final String text;
        final long expires;

        Cached(String text, long expires) {
            this.text = text;
            this.expires = expires;
        }
    }

    private final TextFetcher fetcher;
    private final LongSupplier clock;
    private final Map<String, Cached> cache = new LinkedHashMap<>();

    NewsService(TextFetcher fetcher, LongSupplier clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    public String query(String category, CancelToken token, long timeoutMs) throws IOException {
        String key = FEEDS.containsKey(category) ? category : "latest";
        long now = clock.getAsLong();
        synchronized (cache) {
            Cached cached = cache.get(key);
            if (cached != null && now < cached.expires) return cached.text;
        }
        String xml = fetcher.get(BASE + FEEDS.get(key), token, timeoutMs);
        String text = parse(xml, LABELS.get(key));
        synchronized (cache) {
            cache.put(key, new Cached(text, clock.getAsLong() + CACHE_MS));
        }
        return text;
    }

    static String parse(String xml, String label) throws IOException {
        Document document = parseDocument(xml);
        NodeList items = document.getElementsByTagName("item");
        StringBuilder text = new StringBuilder(label).append("（中新网）：");
        int count = 0;
        for (int index = 0; index < items.getLength() && count < MAX_ITEMS; index++) {
            Node node = items.item(index);
            if (!(node instanceof Element)) continue;
            Element item = (Element) node;
            String title = bounded(child(item, "title"), 120);
            if (title.isEmpty()) continue;
            if (count > 0) text.append('\n');
            text.append(count + 1).append(". ").append(title);
            String date = published(child(item, "pubDate"));
            if (!date.isEmpty()) text.append("（").append(date).append("）");
            String link = bounded(child(item, "link"), 300);
            if (!link.isEmpty()) text.append("\n").append(link);
            count++;
        }
        if (count == 0) throw new IOException("news provider returned no headlines");
        return text.toString();
    }

    private static Document parseDocument(String xml) throws IOException {
        if (xml == null || xml.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")) {
            throw new IOException("news provider returned unsafe RSS");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setExpandEntityReferences(false);
            setOptionalFeature(factory,
                    "http://apache.org/xml/features/disallow-doctype-decl", true);
            setOptionalFeature(factory,
                    "http://xml.org/sax/features/external-general-entities", false);
            setOptionalFeature(factory,
                    "http://xml.org/sax/features/external-parameter-entities", false);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) ->
                    new InputSource(new StringReader("")));
            return builder.parse(new InputSource(new StringReader(xml)));
        } catch (ParserConfigurationException | SAXException | RuntimeException error) {
            throw new IOException("news provider returned invalid RSS", error);
        }
    }

    private static void setOptionalFeature(DocumentBuilderFactory factory, String name,
                                           boolean value) {
        try {
            factory.setFeature(name, value);
        } catch (ParserConfigurationException ignored) {
            // The mandatory doctype ban and empty EntityResolver still prevent remote fetches.
        }
    }

    private static String child(Element item, String name) {
        NodeList children = item.getElementsByTagName(name);
        if (children.getLength() == 0) return "";
        String value = children.item(0).getTextContent();
        return value == null ? "" : value.replaceAll("\\s+", " ").trim();
    }

    private static String bounded(String value, int limit) {
        return value.length() <= limit ? value : value.substring(0, limit);
    }

    private static String published(String value) {
        if (value.isEmpty()) return "";
        List<String> patterns = Arrays.asList(
                "EEE, dd MMM yyyy HH:mm:ss Z",
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "yyyy-MM-dd HH:mm:ss");
        for (String pattern : patterns) {
            SimpleDateFormat parser = new SimpleDateFormat(pattern, Locale.US);
            parser.setLenient(true);
            try {
                Date date = parser.parse(value);
                SimpleDateFormat output = new SimpleDateFormat("MM月dd日 HH:mm", Locale.CHINA);
                output.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
                return output.format(date);
            } catch (ParseException ignored) {
                // Try the next common RSS date shape.
            }
        }
        return bounded(value, 40);
    }
}
