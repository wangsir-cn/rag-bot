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
 * Web 页面抓取工具：访问 URL 并提取正文文本。
 *
 * <p>同时暴露 {@code web_fetch}（与 Harness 内置工具同名，便于模型/历史记忆直接复用）
 * 和 {@code fetch_webpage}（旧名，保留兼容）两个入口，逻辑一致。</p>
 */
@Component
public class WebFetchTools {

    private static final Logger log = LoggerFactory.getLogger(WebFetchTools.class);
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    @Tool(name = "web_fetch", description = "访问指定 URL，抓取页面正文内容（去除 HTML 标签）。返回文本。")
    public String webFetch(
            @ToolParam(name = "url", description = "目标 URL") String url,
            @ToolParam(name = "maxLength", description = "最大返回字符数，默认 8000") Integer maxLength) {
        return doFetch(url, maxLength);
    }

    @Tool(name = "fetch_webpage", description = "访问指定 URL，抓取页面正文内容（web_fetch 的别名）。")
    public String fetchWebpage(
            @ToolParam(name = "url", description = "目标 URL") String url,
            @ToolParam(name = "maxLength", description = "最大返回字符数，默认 8000") Integer maxLength) {
        return doFetch(url, maxLength);
    }

    private String doFetch(String url, Integer maxLength) {
        int max = maxLength != null ? maxLength : 8000;
        log.info("Fetching: {}", url);
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .timeout(Duration.ofSeconds(25))
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                return "抓取失败：HTTP " + response.statusCode() + "（" + url + "）";
            }
            String body = response.body();
            if (body == null || body.isEmpty()) {
                return "页面内容为空";
            }
            String text = body
                    .replaceAll("(?s)<script[^>]*>.*?</script>", " ")
                    .replaceAll("(?s)<style[^>]*>.*?</style>", " ")
                    .replaceAll("(?s)<noscript[^>]*>.*?</noscript>", " ")
                    .replaceAll("(?s)<!--.*?-->", " ")
                    .replaceAll("(?s)<[^>]+>", " ")
                    .replace("&nbsp;", " ")
                    .replace("&amp;", "&")
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&quot;", "\"")
                    .replaceAll("\\s+", " ")
                    .trim();
            if (text.isEmpty()) {
                return "页面正文为空（可能是 JS 渲染页面，静态抓取拿不到内容）";
            }
            if (text.length() > max) {
                text = text.substring(0, max) + "\n...(截断，共 " + text.length() + " 字符)";
            }
            return text;
        } catch (Exception e) {
            log.error("Fetch failed: {}", url, e);
            return "抓取失败: " + e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }
}
