package com.example.ragbot.agent.tools;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * 时间和计算工具
 */
@Component
public class UtilityTools {

    @Tool(name = "get_current_time", description = "获取当前时间，可指定时区。默认 Asia/Shanghai。")
    public String getCurrentTime(
            @ToolParam(name = "timezone", description = "IANA 时区名，如 Asia/Shanghai") String timezone) {
        String tz = timezone != null ? timezone : "Asia/Shanghai";
        return LocalDateTime.now(ZoneId.of(tz)).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }

    @Tool(name = "calculate", description = "计算数学表达式，如 '123 + 456' 或 'sqrt(16)'。")
    public String calculate(
            @ToolParam(name = "expression", description = "数学表达式") String expression) {
        try {
            // 使用 Python 做计算更灵活
            String[] cmd = {"python", "-c", "print(" + expression + ")"};
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line);
            p.waitFor(10, TimeUnit.SECONDS);
            return sb.toString().trim();
        } catch (Exception e) {
            return "计算失败: " + e.getMessage();
        }
    }

    @Tool(name = "base64_encode", description = "Base64 编码字符串。")
    public String base64Encode(
            @ToolParam(name = "text", description = "要编码的文本") String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Tool(name = "base64_decode", description = "Base64 解码字符串。")
    public String base64Decode(
            @ToolParam(name = "text", description = "要解码的 Base64 文本") String text) {
        try {
            return new String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "解码失败: " + e.getMessage();
        }
    }

    @Tool(name = "hash_text", description = "计算文本的 SHA-256 哈希值。")
    public String hashText(
            @ToolParam(name = "text", description = "要哈希的文本") String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "哈希失败: " + e.getMessage();
        }
    }
}
