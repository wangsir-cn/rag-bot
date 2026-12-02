package com.example.ragbot.agent.tools;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * Shell 命令执行工具
 */
@Component
public class ShellTools {

    private static final Logger log = LoggerFactory.getLogger(ShellTools.class);

    @Tool(name = "run_command", description = "在本地执行 shell 命令，返回 stdout+stderr。timeoutSeconds 控制超时。")
    public String runCommand(
            @ToolParam(name = "command", description = "要执行的命令") String command,
            @ToolParam(name = "timeoutSeconds", description = "超时秒数，默认 60") Integer timeoutSeconds) {
        int timeout = timeoutSeconds != null ? timeoutSeconds : 60;
        log.info("Executing command: {} (timeout: {}s)", command, timeout);
        try {
            ProcessBuilder pb = new ProcessBuilder("bash", "-c", command);
            pb.redirectErrorStream(true);
            Process process = pb.start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
            }
            boolean finished = process.waitFor(timeout, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "命令超时（" + timeout + "秒）\n已输出:\n" + output;
            }
            int exitCode = process.exitValue();
            String result = output.toString();
            if (result.length() > 8000) {
                result = result.substring(0, 8000) + "\n...(截断，共 " + result.length() + " 字符)";
            }
            return "[exit " + exitCode + "]\n" + result;
        } catch (Exception e) {
            return "执行失败: " + e.getMessage();
        }
    }
}
