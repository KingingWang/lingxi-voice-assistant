package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import app.lingxi.assistant.screen.NodeIndex.Node;

public class NodeIndexTest {
    @Test public void findsClickableNodeByExactText() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "播放", "", true, 100, 100, 200, 200));
        nodes.add(new Node(1, "收藏", "", true, 300, 100, 400, 200));
        NodeIndex index = new NodeIndex(nodes);

        assertEquals(0, index.findTappable("播放").getId());
        assertEquals(1, index.findTappable("收藏").getId());
        assertNull(index.findTappable("不存在"));
    }

    @Test public void prefersExactMatchOverSubstring() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "播放西游记第一集", "", true, 0, 0, 100, 100));
        nodes.add(new Node(1, "播放", "", true, 200, 0, 300, 100));
        NodeIndex index = new NodeIndex(nodes);

        assertEquals(1, index.findTappable("播放").getId());
    }

    @Test public void computesLiveCenter() {
        Node node = new Node(0, "确认", "", true, 100, 200, 300, 400);
        assertEquals(200, node.centerX());
        assertEquals(300, node.centerY());
    }

    @Test public void findByIdReturnsNullForUnknown() {
        NodeIndex index = new NodeIndex(new ArrayList<>());
        assertNull(index.findById(7));
    }

    @Test public void identifiesNetworkDiskDismissNode() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "百度网盘", "", true, 0, 0, 100, 100));
        nodes.add(new Node(1, "我不需要", "", true, 0, 500, 100, 600));
        assertTrue(new NodeIndex(nodes).videoActionHint(1_920, 1_200).contains("节点 1"));
    }

    @Test public void identifiesLargeBlankPreviewInsteadOfEpisode() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "快速搜索", "", true, 825, 435, 1005, 495));
        nodes.add(new Node(1, "", "", true, 75, 15, 795, 495));
        String hint = new NodeIndex(nodes).videoActionHint(1_920, 1_200);
        assertTrue(hint.contains("节点 1"));
        assertTrue(hint.contains("不要重复点第01集"));
    }

    @Test public void descendantLabelsDoNotHideAnOtherwiseBlankPreview() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "快速搜索", "", true, 825, 435, 1005, 495));
        nodes.add(new Node(1, "西游记 第01集", "", "", "",
                true, false, false, true, true, 75, 15, 795, 495));
        String hint = new NodeIndex(nodes).videoActionHint(1_920, 1_200);
        assertTrue(hint.contains("节点 1"));
        assertEquals("西游记 第01集", nodes.get(1).getText());
        assertEquals("", nodes.get(1).getOwnText());
    }

    @Test public void identifiesPreviewWhileDetailIsStillLoading() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(3, "", "", true, 75, 15, 795, 495));
        String hint = new NodeIndex(nodes).videoActionHint(1_920, 1_200);
        assertTrue(hint.contains("节点 3"));
        assertTrue(hint.contains("点它全屏"));
    }

    @Test public void coverageAndSensitiveRegionsGateCoordinateActions() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "播放", "", true, 0, 0, 100, 100));
        List<int[]> regions = new ArrayList<>();
        regions.add(new int[]{500, 500, 700, 700});
        NodeIndex complete = new NodeIndex(nodes, true, false, regions);
        assertTrue(complete.isCoverageComplete());
        assertFalse(complete.hasStaticSensitiveText());
        assertTrue(complete.isSensitivePoint(600, 600));
        assertTrue("region edges must count as inside", complete.isSensitivePoint(500, 500));
        assertFalse(complete.isSensitivePoint(80, 80));

        NodeIndex partial = new NodeIndex(nodes, false, true, new ArrayList<int[]>());
        assertFalse(partial.isCoverageComplete());
        assertTrue(partial.hasStaticSensitiveText());
        assertFalse(partial.isSensitivePoint(600, 600));
    }

    @Test public void legacyConstructorAssumesCompleteCoverageWithoutRegions() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "播放", "", true, 0, 0, 100, 100));
        NodeIndex index = new NodeIndex(nodes);
        assertTrue(index.isCoverageComplete());
        assertFalse(index.hasStaticSensitiveText());
        assertFalse(index.isSensitivePoint(10, 10));
    }

    @Test public void localFocusAndEnabledFactsNeverLeakIntoModelNodeMaps() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "播放", "", true, true, true,
                false, false, 0, 0, 100, 100));
        NodeIndex index = new NodeIndex(nodes, true, false, new ArrayList<int[]>(), 0);
        assertTrue(index.getNodes().get(0).isFocused());
        assertTrue(index.getNodes().get(0).isSelected());
        assertFalse(index.getNodes().get(0).isEnabled());
        assertFalse(index.getNodes().get(0).isVisible());
        String uploaded = app.lingxi.assistant.util.Json.write(index.toMapList(100, 100));
        assertFalse(uploaded.contains("focused"));
        assertFalse(uploaded.contains("selected"));
        assertFalse(uploaded.contains("enabled"));
        assertFalse(uploaded.contains("visible"));
    }

    @Test public void staticResourceMetadataStaysLocalAndIsNotOfferedAsATarget() {
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(0, "红楼梦", "", "红楼梦", "", false,
                false, false, true, true, 10, 10, 80, 40,
                "com.huawei.himovceie:id/tvName"));
        nodes.add(new Node(1, "可点击卡片", "", "", "", true,
                false, false, true, true, 0, 0, 100, 100, ""));
        NodeIndex index = new NodeIndex(nodes);

        assertEquals("com.huawei.himovceie:id/tvName", nodes.get(0).getResourceId());
        String uploaded = app.lingxi.assistant.util.Json.write(index.toMapList(100, 100));
        assertFalse(uploaded.contains("resource"));
        assertFalse(uploaded.contains("红楼梦"));
        assertTrue(uploaded.contains("clickable"));
        assertEquals(1, index.toMapList(100, 100).size());
    }
}
