package com.example.ragbot.agent.tools;

import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 文件操作工具：读、写、列目录、删文件
 */
@Component
public class FileTools {

    private static final Logger log = LoggerFactory.getLogger(FileTools.class);
    private final Path baseDir;

    public FileTools() {
        this.baseDir = Paths.get(System.getProperty("user.dir"));
    }

    public FileTools(String baseDirPath) {
        this.baseDir = Paths.get(baseDirPath);
    }

    @Tool(name = "read_file", description = "读取指定路径的文件内容。path 是相对或绝对路径。")
    public String readFile(
            @ToolParam(name = "path", description = "文件路径") String path) {
        try {
            Path filePath = resolvePath(path);
            if (!Files.exists(filePath)) {
                return "文件不存在: " + path;
            }
            return Files.readString(filePath);
        } catch (IOException e) {
            return "读取失败: " + e.getMessage();
        }
    }

    @Tool(name = "write_file", description = "写入内容到指定文件。自动创建父目录。")
    public String writeFile(
            @ToolParam(name = "path", description = "文件路径") String path,
            @ToolParam(name = "content", description = "文件内容") String content) {
        try {
            Path filePath = resolvePath(path);
            Files.createDirectories(filePath.getParent());
            Files.writeString(filePath, content, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            return "已写入: " + path + " (" + content.length() + " 字符)";
        } catch (IOException e) {
            return "写入失败: " + e.getMessage();
        }
    }

    @Tool(name = "list_directory", description = "列出目录下的文件和子目录。")
    public String listDirectory(
            @ToolParam(name = "path", description = "目录路径，'.' 表示当前目录") String path) {
        try {
            Path dirPath = ".".equals(path) ? baseDir : resolvePath(path);
            if (!Files.isDirectory(dirPath)) {
                return "不是目录: " + path;
            }
            try (Stream<Path> stream = Files.list(dirPath)) {
                return stream.map(p -> {
                    String name = p.getFileName().toString();
                    return Files.isDirectory(p) ? "📁 " + name : "📄 " + name;
                }).collect(Collectors.joining("\n"));
            }
        } catch (IOException e) {
            return "列出失败: " + e.getMessage();
        }
    }

    @Tool(name = "delete_file", description = "删除指定文件。")
    public String deleteFile(
            @ToolParam(name = "path", description = "文件路径") String path) {
        try {
            Path filePath = resolvePath(path);
            if (!Files.exists(filePath)) {
                return "文件不存在: " + path;
            }
            Files.delete(filePath);
            return "已删除: " + path;
        } catch (IOException e) {
            return "删除失败: " + e.getMessage();
        }
    }

    @Tool(name = "search_files", description = "在指定目录下按文件名模式搜索文件。")
    public String searchFiles(
            @ToolParam(name = "directory", description = "搜索目录") String directory,
            @ToolParam(name = "pattern", description = "文件名通配符，如 *.java 或 *report*") String pattern) {
        try {
            Path dirPath = resolvePath(directory);
            PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
            try (Stream<Path> stream = Files.walk(dirPath)) {
                List<String> results = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> matcher.matches(p.getFileName()))
                        .map(p -> p.toString())
                        .collect(Collectors.toList());
                return results.isEmpty() ? "未找到匹配文件" : String.join("\n", results);
            }
        } catch (IOException e) {
            return "搜索失败: " + e.getMessage();
        }
    }

    private Path resolvePath(String path) {
        Path p = Paths.get(path);
        return p.isAbsolute() ? p : baseDir.resolve(p);
    }
}
