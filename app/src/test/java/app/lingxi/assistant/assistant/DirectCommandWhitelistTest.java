package app.lingxi.assistant.assistant;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

public final class DirectCommandWhitelistTest {
    @Test public void parsesMarkdownCommentsBulletsAndMappings() {
        Map<String, String> commands = DirectCommandWhitelist.parse(
                "# 说明\n\n- 上一首\n继续放 => 继续播放\n音量调大\n");
        assertEquals("上一首", commands.get("上一首"));
        assertEquals("继续播放", commands.get("继续放"));
        assertEquals("音量调大", commands.get("音量调大"));
        assertEquals(3, commands.size());
    }

    @Test public void shippedDocumentContainsEveryRequestedCommand() {
        Map<String, String> commands = DirectCommandWhitelist.parse(
                PromptTestFiles.read(DirectCommandWhitelist.ASSET));
        for (String command : new String[]{"上一首", "下一首", "暂停", "继续放", "继续播放",
                "音量大一点", "音量小一点"}) {
            assertEquals(command, commands.get(command));
        }
        assertTrue(commands.containsKey("音量调大"));
        assertTrue(commands.containsKey("音量小一点"));
        assertEquals("音量大一点", commands.get("音量调大"));
    }

    @Test public void volumePhrasesMapToCanonicalSharjeckCommands() {
        Map<String, String> commands = DirectCommandWhitelist.parse(
                PromptTestFiles.read(DirectCommandWhitelist.ASSET));
        for (String phrase : new String[]{"音量调大", "音量大一点", "音量大点", "增大音量",
                "声音大一点", "声音大点", "大点声"}) {
            assertEquals(phrase, "音量大一点", commands.get(phrase));
        }
        for (String phrase : new String[]{"音量调小", "音量小一点", "音量小点", "减小音量",
                "声音小一点", "声音小点", "小点声"}) {
            assertEquals(phrase, "音量小一点", commands.get(phrase));
        }
        assertEquals("音量大一点", commands.get("音量加"));
        assertEquals("音量小一点", commands.get("音量减"));
    }

    @Test public void rejectsUnsafeDuplicateAndEmptyDocuments() {
        assertThrows(IllegalArgumentException.class,
                () -> DirectCommandWhitelist.parse("# 只有说明"));
        assertThrows(IllegalArgumentException.class,
                () -> DirectCommandWhitelist.parse("关闭wifi"));
        assertThrows(IllegalArgumentException.class,
                () -> DirectCommandWhitelist.parse("播放河南坠子"));
        assertThrows(IllegalArgumentException.class,
                () -> DirectCommandWhitelist.parse("暂停\n暂 停"));
        assertThrows(IllegalArgumentException.class,
                () -> DirectCommandWhitelist.parse("暂停 => "));
    }
}
