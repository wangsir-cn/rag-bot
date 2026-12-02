package com.example.ragbot.agent.skill;

import com.example.ragbot.agent.config.AgentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * 技能（Skill）目录扫描。
 * <p>约定：技能是 Markdown 文件，可以是 skills/xxx.md，也可以是 skills/xxx/SKILL.md。
 * 文件头部的 YAML front matter（--- 包裹）里的 name / description 会被读取，
 * 没有就用文件名作为名称、正文首行作为描述。
 */
@Component
public class AgentSkillService {

    private static final Logger log = LoggerFactory.getLogger(AgentSkillService.class);
    private static final int MAX_SKILLS = 200;

    private final AgentProperties properties;

    public AgentSkillService(AgentProperties properties) {
        this.properties = properties;
    }

    public List<Map<String, Object>> list() {
        Set<Path> dirs = new LinkedHashSet<>();
        addDir(dirs, properties.getSkillsPath());
        addDir(dirs, Paths.get(properties.getWorkspacePath()).resolve("skills").toString());
        addDir(dirs, Paths.get("skills").toString());

        List<Map<String, Object>> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Path dir : dirs) {
            if (result.size() >= MAX_SKILLS) break;
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> stream = Files.walk(dir, 2)) {
                stream.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().toLowerCase().endsWith(".md"))
                        .sorted()
                        .forEach(p -> {
                            if (result.size() >= MAX_SKILLS) return;
                            Map<String, Object> skill = describe(p, dir);
                            if (skill != null && seen.add(String.valueOf(skill.get("name")))) {
                                result.add(skill);
                            }
                        });
            } catch (IOException e) {
                log.warn("Failed to scan skill dir {}: {}", dir, e.getMessage());
            }
        }
        return result;
    }

    private void addDir(Set<Path> dirs, String raw) {
        if (raw == null || raw.isBlank()) return;
        dirs.add(Paths.get(raw).toAbsolutePath().normalize());
    }

    private Map<String, Object> describe(Path file, Path root) {
        try {
            List<String> lines = Files.readAllLines(file);
            String name = null;
            String description = null;
            int bodyStart = 0;

            if (!lines.isEmpty() && lines.get(0).trim().equals("---")) {
                for (int i = 1; i < lines.size(); i++) {
                    String line = lines.get(i).trim();
                    if (line.equals("---")) {
                        bodyStart = i + 1;
                        break;
                    }
                    int idx = line.indexOf(':');
                    if (idx <= 0) continue;
                    String key = line.substring(0, idx).trim().toLowerCase();
                    String value = line.substring(idx + 1).trim().replaceAll("^[\"']|[\"']$", "");
                    if (key.equals("name")) name = value;
                    else if (key.equals("description") || key.equals("summary")) {
                        if (description == null) description = value;
                    }
                }
            }

            if (name == null || name.isBlank()) {
                String fileName = file.getFileName().toString();
                name = fileName.equalsIgnoreCase("SKILL.md")
                        ? file.getParent().getFileName().toString()
                        : fileName.substring(0, fileName.length() - 3);
            }
            if (description == null || description.isBlank()) {
                for (int i = bodyStart; i < Math.min(lines.size(), bodyStart + 20); i++) {
                    String text = lines.get(i).replaceAll("^#+\\s*", "").trim();
                    if (!text.isBlank()) {
                        description = text;
                        break;
                    }
                }
            }
            if (description != null && description.length() > 160) {
                description = description.substring(0, 160) + "…";
            }

            Map<String, Object> info = new LinkedHashMap<>();
            info.put("name", name);
            info.put("description", description == null ? "" : description);
            info.put("file", root.relativize(file).toString().replace('\\', '/'));
            return info;
        } catch (Exception e) {
            log.warn("Failed to read skill {}: {}", file, e.getMessage());
            return null;
        }
    }
}
