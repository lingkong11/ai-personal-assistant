package com.ai.kb.agent.tool;

import com.ai.kb.agent.AgentTrace;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UtilityToolsTest {

    private AgentTrace trace;
    private UtilityTools tools;

    @BeforeEach
    void setUp() {
        trace = new AgentTrace();
        trace.clear();
        tools = new UtilityTools(trace);
    }

    @AfterEach
    void tearDown() {
        trace.clear();
    }

    @Test
    void currentTime_defaultsToShanghai() {
        String out = tools.currentTime(null);
        assertTrue(out.contains("Asia/Shanghai"), out);
        assertEquals(1, trace.steps().size());
        assertEquals("current_time", trace.steps().get(0).tool());
    }

    @Test
    void currentTime_usesGivenZone() {
        assertTrue(tools.currentTime("UTC").contains("UTC"));
    }

    @Test
    void currentTime_invalidZoneReturnsHint() {
        assertTrue(tools.currentTime("Mars/Olympus").contains("无法识别的时区"));
    }

    @Test
    void calculate_returnsResult() {
        assertEquals("2+3*4 = 14", tools.calculate("2+3*4"));
        assertEquals("calculate", trace.steps().get(0).tool());
    }

    @Test
    void calculate_invalidExpressionReturnsError() {
        assertTrue(tools.calculate("2+").startsWith("计算失败"));
    }
}
