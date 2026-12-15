package app.lingxi.assistant.config;

import java.util.ArrayList;
import java.util.List;

final class MemoryPolicy {
    private MemoryPolicy() { }

    static boolean acceptable(String text) {
        if (text == null || text.trim().isEmpty()) return false;
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        return !lower.matches(".*(密码|验证码|银行卡|身份证|病历|支付密码|api[ _-]?key|access[ _-]?token|sk-[a-z0-9]).*");
    }

    static List<String> append(List<String> current, String text) {
        ArrayList<String> items = current == null ? new ArrayList<>() : new ArrayList<>(current);
        if (text == null) return items;
        String item = text.trim().replaceAll("\\s+", " ");
        if (item.isEmpty() || !acceptable(item)) return items;
        if (item.length() > MemoryStore.MAX_ITEM_CHARS) {
            item = item.substring(0, MemoryStore.MAX_ITEM_CHARS);
        }
        items.remove(item);
        items.add(item);
        while (items.size() > MemoryStore.MAX_ITEMS
                || MemoryStore.totalChars(items) > MemoryStore.MAX_TOTAL_CHARS) {
            items.remove(0);
        }
        return items;
    }
}
