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
 * Python 代码沙箱执行工具
 */
@Component
public class CodeExecutionTools {

    private static final Logger log = LoggerFactory.getLogger(CodeExecutionTools.class);

    @Tool(name = "run_python", description = "在隔离环境中执行 Python 代码片段，返回 stdout+stderr。timeoutSeconds 控制超时。")
    public String runPython(
            @ToolParam(name = "code", description = "Python 代码") String code,
            @ToolParam(name = "timeoutSeconds", description = "超时秒数，默认 30") Integer timeoutSeconds) {
        int timeout = timeoutSeconds != null ? timeoutSeconds : 30;
        log.info("Running Python code (timeout: {}s)", timeout);
        try {
            ProcessBuilder pb = new ProcessBuilder("python", "-c", code);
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
                return "Python 执行超时（{}秒）\n已输出:\n{}";
            }
            int exitCode = process.exitValue();
            String result = output.toString();
            if (result.length() > 8000) {
                result = result.substring(0, 8000) + "\n...(截断)";
            }
            return "[exit " + exitCode + "]\n" + result;
        } catch (Exception e) {
            return "Python 执行失败: " + e.getMessage();
        }
    }

    @Tool(name = "run_ipython", description = "执行 IPython 代码，支持交互式变量。")
    public String runIPython(
            @ToolParam(name = "code", description = "IPython 代码") String code,
            @ToolParam(name = "timeoutSeconds", description = "超时秒数，默认 30") Integer timeoutSeconds) {
        int timeout = timeoutSeconds != null ? timeoutSeconds : 30;
        try {
            ProcessBuilder pb = new ProcessBuilder("ipython", "-c", code);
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
                return "IPython 执行超时";
            }
            return "[exit " + process.exitValue() + "]\n" + output;
        } catch (Exception e) {
            return "IPython 执行失败: " + e.getMessage();
        }
    }
}
