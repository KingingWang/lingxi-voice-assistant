package app.lingxi.assistant.util;

import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class JsonTest {
    @Test
    public void parsesNestedValues() {
        Map<String, Object> value = Json.parseObject(
                "{\"a\":1,\"b\":[true,null,\"x\"],\"c\":{\"d\":-2.5}}");
        assertEquals(1L, value.get("a"));
        List<?> b = (List<?>) value.get("b");
        assertEquals(Boolean.TRUE, b.get(0));
        assertNull(b.get(1));
        assertEquals("x", b.get(2));
        Map<?, ?> c = (Map<?, ?>) value.get("c");
        assertEquals(-2.5, c.get("d"));
    }

    @Test
    public void escapesAndRoundTrips() {
        String text = "引号\" 换行\\n 中文";
        String json = Json.write(Json.obj("k", text));
        Map<String, Object> parsed = Json.parseObject(json);
        assertEquals(text, parsed.get("k"));
    }

    @Test
    public void rejectsTrailingContent() {
        try {
            Json.parse("{} {}");
            throw new AssertionError("expected failure");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("trailing"));
        }
    }
}
