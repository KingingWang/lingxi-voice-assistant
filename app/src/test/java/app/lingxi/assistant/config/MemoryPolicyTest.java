package app.lingxi.assistant.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class MemoryPolicyTest {
    @Test public void capsItemCountAndDeduplicates() {
        List<String> items = new ArrayList<>();
        for (int i = 0; i < 10; i++) items = MemoryPolicy.append(items, "偏好" + i);
        items = MemoryPolicy.append(items, "偏好9");
        assertEquals(8, items.size());
        assertEquals("偏好2", items.get(0));
        assertEquals("偏好9", items.get(7));
    }

    @Test public void capsTotalCharactersAndSingleItem() {
        List<String> items = new ArrayList<>();
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 120; i++) longText.append('记');
        items = MemoryPolicy.append(items, longText.toString());
        assertEquals(80, items.get(0).length());
        for (int i = 0; i < 7; i++) items = MemoryPolicy.append(items, i + longText.toString());
        assertTrue(MemoryStore.totalChars(items) <= 400);
        assertTrue(items.size() <= 8);
    }

    @Test public void rejectsSecretsAndSensitiveRecords() {
        List<String> items = new ArrayList<>();
        items = MemoryPolicy.append(items, "喜欢京剧");
        items = MemoryPolicy.append(items, "我的银行卡密码是123456");
        items = MemoryPolicy.append(items, "test-api-key");
        assertEquals(1, items.size());
        assertEquals("喜欢京剧", items.get(0));
    }
}
