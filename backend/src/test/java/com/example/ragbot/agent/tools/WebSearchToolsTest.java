package com.example.ragbot.agent.tools;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * web_search 的通道降级验证：用本地 HttpServer 冒充 Tavily / DuckDuckGo，
 * 断言「连续 N 次失败后切走、成功一次清零、窗口到期后探测恢复」三件事。
 */
class WebSearchToolsTest {

    private HttpServer server;
    private WebSearchTools tools;

    private final AtomicInteger tavilyHit = new AtomicInteger();
    private final AtomicInteger ddgHit = new AtomicInteger();
    private volatile int tavilyStatus = 432;
    private volatile String tavilyBody = "{}";

    private static final String TAVILY_OK_BODY = """
            {"answer":"这是 Tavily 摘要","results":[{"title":"T1","url":"https://a.example","content":"C1"}]}
            """;

    private static final String DDG_HTML = """
            <div><a class="result__a" href="https://example.com/a">示例标题</a></div>
            <div><a class="result__snippet">示例摘要文字</a></div>
            """;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/tavily", this::handleTavily);
        server.createContext("/ddg", this::handleDdg);
        server.start();

        tools = new WebSearchTools();
        ReflectionTestUtils.setField(tools, "tavilyApiKey", "test-key");
        ReflectionTestUtils.setField(tools, "tavilyUrl", "http://127.0.0.1:" + port + "/tavily");
        ReflectionTestUtils.setField(tools, "duckDuckGoUrl", "http://127.0.0.1:" + port + "/ddg");
        ReflectionTestUtils.setField(tools, "failThreshold", 3);
        ReflectionTestUtils.setField(tools, "probeIntervalSeconds", 300L);
        tools.init();
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    @Test
    void fallsBackAfterThreeConsecutiveFailures() {
        tavilyStatus = 432; // 额度用尽

        String first = tools.webSearch("q1", 1);
        String second = tools.webSearch("q2", 1);
        assertTrue(first.contains("额度已用尽"), "第 1 次失败应原样返回 Tavily 提示: " + first);
        assertTrue(second.contains("额度已用尽"), "第 2 次失败应原样返回 Tavily 提示: " + second);
        assertEquals(2, tavilyHit.get());
        assertEquals(0, ddgHit.get(), "未达阈值不应提前降级");

        String third = tools.webSearch("q3", 1);
        assertEquals(3, tavilyHit.get());
        assertEquals(1, ddgHit.get(), "第 3 次失败后应立即补一次 DuckDuckGo");
        assertTrue(third.contains("示例标题"), "第 3 次应拿到备用通道结果: " + third);

        String fourth = tools.webSearch("q4", 1);
        assertEquals(3, tavilyHit.get(), "降级窗口内不应再请求 Tavily");
        assertEquals(2, ddgHit.get());
        assertTrue(fourth.contains("示例标题"));

        assertTrue(tools.isTavilySuspended());
        assertEquals("duckduckgo", tools.currentProvider());
    }

    @Test
    void successResetsFailureCounter() {
        tavilyStatus = 432;
        assertTrue(tools.webSearch("q1", 1).contains("额度已用尽"));
        assertTrue(tools.webSearch("q2", 1).contains("额度已用尽"));

        tavilyStatus = 200;
        tavilyBody = TAVILY_OK_BODY;
        String recovered = tools.webSearch("q3", 1);
        assertTrue(recovered.contains("Tavily 摘要"), "成功一次后应恢复正常结果: " + recovered);
        assertFalse(tools.isTavilySuspended());
        assertEquals("tavily", tools.currentProvider());

        tavilyStatus = 432;
        String afterReset = tools.webSearch("q4", 1);
        assertTrue(afterReset.contains("额度已用尽"));
        assertFalse(tools.isTavilySuspended(), "失败计数已清零，单次失败不应触发降级");
        assertEquals(0, ddgHit.get(), "计数清零后不该走备用通道");
    }

    @Test
    void probesAgainAfterWindowExpires() {
        tavilyStatus = 432;
        tools.webSearch("q1", 1);
        tools.webSearch("q2", 1);
        tools.webSearch("q3", 1);
        assertTrue(tools.isTavilySuspended());
        assertEquals(3, tavilyHit.get());

        // 把窗口截止时间拨到过去，模拟「5 分钟到了」
        ReflectionTestUtils.setField(tools, "tavilySuspendUntil", System.currentTimeMillis() - 1_000L);
        assertFalse(tools.isTavilySuspended());

        tavilyStatus = 200;
        tavilyBody = TAVILY_OK_BODY;
        String probe = tools.webSearch("q4", 1);
        assertEquals(4, tavilyHit.get(), "窗口到期后应放一次请求探测 Tavily");
        assertTrue(probe.contains("Tavily 摘要"), "探测成功应直接返回 Tavily 结果: " + probe);
        assertFalse(tools.isTavilySuspended());
        assertEquals("tavily", tools.currentProvider());
    }

    private void handleTavily(HttpExchange exchange) throws IOException {
        tavilyHit.incrementAndGet();
        byte[] body = tavilyBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(tavilyStatus, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    private void handleDdg(HttpExchange exchange) throws IOException {
        ddgHit.incrementAndGet();
        byte[] body = DDG_HTML.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }
}
