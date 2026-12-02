package com.example.ragbot.agent.tools;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Web 页面抓取工具：访问 URL 并提取正文文本
 */
@Component
public class WebFetchTools {

    private static final Logger log = LoggerFactory.getLogger(WebFetchTools.class);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Tool(name = "fetch_webpage", description = "访问指定 URL，抓取页面正文内容（去除 HTML 标签）。返回文本。")
    public String fetchWebpage(
            @ToolParam(name = "url", description = "目标 URL") String url,
            @ToolParam(name = "maxLength", description = "最大返回字符数，默认 5000") Integer maxLength) {
        int max = maxLength != null ? maxLength : 5000;
        log.info("Fetching: {}", url);
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AgentBot/1.0")
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            String body = response.body();
            if (body == null || body.isEmpty()) {
                return "页面内容为空";
            }
            // Strip HTML tags, scripts, styles
            String text = body
                    .replaceAll("(?s)<script[^>]*>.*?</script>", "")
                    .replaceAll("(?s)<style[^>]*>.*?</style>", "")
                    .replaceAll("(?s)<[^>]+>", " ")
                    .replaceAll("&nbsp;", " ")
                    .replaceAll("&amp;", "&")
                    .replaceAll("&lt;", "<")
                    .replaceAll("&gt;", ">")
                    .replaceAll("\\s+", " ")
                    .trim();
            if (text.length() > max) {
                text = text.substring(0, max) + "\n...(截断，共 " + text.length() + " 字符)";
            }
            return text;
        } catch (Exception e) {
            log.error("Fetch failed: {}", url, e);
            return "抓取失败: " + e.getMessage();
        }
    }
}
