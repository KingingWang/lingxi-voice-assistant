package app.lingxi.assistant.info;

import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class NewsServiceTest {
    private static String rss(int count) {
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<rss version=\"2.0\"><channel><title>中新网</title>");
        for (int index = 1; index <= count; index++) {
            xml.append("<item><title>新闻").append(index).append("</title>")
                    .append("<link>https://example.org/").append(index).append("</link>")
                    .append("<pubDate>Wed, 16 Dec 2026 10:30:00 +0800</pubDate>")
                    .append("<description>不应返回的正文</description></item>");
        }
        return xml.append("</channel></rss>").toString();
    }

    @Test public void returnsOnlyFiveRecentHeadlinesWithTimeAndLink() throws Exception {
        String text = NewsService.parse(rss(7), "最近新闻");
        assertTrue(text.startsWith("最近新闻（中新网）："));
        assertTrue(text.contains("1. 新闻1（12月16日 10:30）"));
        assertTrue(text.contains("https://example.org/5"));
        assertFalse(text.contains("新闻6"));
        assertFalse(text.contains("不应返回的正文"));
    }

    @Test public void cachesEachCategoryAndUsesTheExpectedFeed() throws Exception {
        FakeTextFetcher fetcher = new FakeTextFetcher();
        fetcher.responses.put("scroll-news.xml", rss(2));
        fetcher.responses.put("finance.xml", rss(3));
        AtomicLong now = new AtomicLong(1_000L);
        NewsService service = new NewsService(fetcher, now::get);
        service.query("latest", null, 5_000L);
        service.query("latest", null, 5_000L);
        service.query("finance", null, 5_000L);
        assertEquals(2, fetcher.requests.size());
        assertTrue(fetcher.requests.get(0).endsWith("/rss/scroll-news.xml"));
        assertTrue(fetcher.requests.get(1).endsWith("/rss/finance.xml"));
        now.addAndGet(NewsService.CACHE_MS);
        service.query("latest", null, 5_000L);
        assertEquals(3, fetcher.requests.size());
    }

    @Test public void rejectsDoctypeAndEmptyFeeds() {
        assertThrows(IOException.class, () -> NewsService.parse(
                "<?xml version=\"1.0\"?><!DOCTYPE rss [<!ENTITY x SYSTEM "
                        + "\"https://example.org/entity\">]><rss><channel/></rss>",
                "最近新闻"));
        assertThrows(IOException.class, () -> NewsService.parse(
                "<rss><channel><item><title></title></item></channel></rss>", "最近新闻"));
    }
}
