package com.huhutalk.core.social;

import org.junit.Test;

import static org.junit.Assert.*;

public class GroupSpacePublicationTest {
    @Test public void explicitTextOnly() {
        assertEquals("今天收成不错。", GroupSpacePublication.body("@小枫 帮我发一条空间动态：今天收成不错。", "@小枫"));
        assertEquals("今天收成不错", GroupSpacePublication.body("@小枫 发一条空间动态：今天收成不错", "@小枫"));
        assertEquals("今天收成不错", GroupSpacePublication.body("@小枫 发一条空间动态，内容是今天收成不错", "@小枫"));
        assertEquals("", GroupSpacePublication.body("@小枫 帮我发一条空间动态", "@小枫"));
        assertNull(GroupSpacePublication.body("@小枫 不要帮我发一条空间动态：秘密", "@小枫"));
        assertNull(GroupSpacePublication.body("@小枫 你觉得帮我发一条空间动态怎么样？", "@小枫"));
        assertNull(GroupSpacePublication.body("有人说 @小枫 帮我发一条空间动态：秘密", "@小枫"));
    }
}
