package app.lingxi.assistant.screen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NodeLabelAggregatorTest {
    @Test public void joinsDistinctDescendantLabelsWithBoundedCaps() {
        NodeLabelAggregator labels = NodeLabelAggregator.fromOwn("", "");
        labels.add("河南坠子", "分类");
        labels.add("河南坠子", "分类");
        labels.add("河南坠子大舞台", "");
        labels.add("经典选段", "");
        labels.add("第三首", "");
        labels.add("第四个分类", "");
        labels.add("不应超过数量上限", "");

        assertEquals("河南坠子 河南坠子大舞台 经典选段 第三首", labels.text());
        assertEquals("分类", labels.description());
    }

    @Test public void prefixCheckOnlyAllowsOwnTextExtendingIntoScannedLabel() {
        assertTrue(NodeLabelAggregator.canExtend("", "河南坠子"));
        assertTrue(NodeLabelAggregator.canExtend("河", "河南坠子"));
        assertFalse(NodeLabelAggregator.canExtend("豫剧", "河南坠子"));
        assertFalse(NodeLabelAggregator.canExtend("河南坠子", "河南"));
    }

    @Test public void longLabelsAreTruncatedInsteadOfGrowingTheModelMessage() {
        NodeLabelAggregator labels = NodeLabelAggregator.fromOwn("", "");
        labels.add(new String(new char[100]).replace('\0', '甲'), "");
        labels.add("乙", "");

        assertEquals(new String(new char[20]).replace('\0', '甲') + " 乙", labels.text());
    }
}
