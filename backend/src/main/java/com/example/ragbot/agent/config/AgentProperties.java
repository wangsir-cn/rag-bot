package com.example.ragbot.agent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

@Configuration
@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    private String model = "dashscope:qwen-plus";
    private String sysPrompt = """
            You are a powerful AI Agent with access to many tools. You can:
            - Search the web for information
            - Query knowledge bases (RAG)
            - Read and write files
            - Execute shell commands
            - Run Python code in a sandbox
            - Browse web pages
            - Manage MCP servers and skills
            - Spawn sub-agents for parallel work
            - Plan complex tasks
            
            Always think step by step, use tools when needed, and provide clear answers.
            Respond in Chinese unless the user asks for another language.
            """;

    private String workspacePath = "./agent-workspace";
    private String stateStorePath = "./agent-state";
    /** 聊天会话存档目录（每个用户一个子目录） */
    private String sessionsPath = "./agent-sessions";
    /** 技能目录（存放 *.md 或 SKILL.md） */
    private String skillsPath = "./agent-workspace/skills";
    /** 本地 RAG 后端地址，供 rag_query 工具调用 */
    private String ragBackendUrl = "http://localhost:8090";
    private int maxIters = 30;
    private int compactionTriggerMessages = 40;
    private int compactionKeepMessages = 15;
    private boolean enablePlanMode = true;
    private boolean enableMetaTool = true;
    private boolean enableTaskList = true;
    /** 缓存的 agent 实例上限（按 userId:sessionId） */
    private int maxCachedAgents = 50;

    // MCP servers config: name -> {transport, command/url, args, headers}
    private Map<String, McpServerConfig> mcpServers = Map.of();

    // Skills: list of skill directories
    private java.util.List<String> skillPaths = java.util.List.of();

    public static class McpServerConfig {
        private String transport = "stdio"; // stdio, sse, streamableHttp
        private String command;
        private java.util.List<String> args = java.util.List.of();
        private String url;
        private Map<String, String> headers = Map.of();

        // getters/setters
        public String getTransport() { return transport; }
        public void setTransport(String transport) { this.transport = transport; }
        public String getCommand() { return command; }
        public void setCommand(String command) { this.command = command; }
        public java.util.List<String> getArgs() { return args; }
        public void setArgs(java.util.List<String> args) { this.args = args; }
        public String getUrl() { return url; }
        public void setUrl(String url) { this.url = url; }
        public Map<String, String> getHeaders() { return headers; }
        public void setHeaders(Map<String, String> headers) { this.headers = headers; }
    }

    // getters/setters
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public String getSysPrompt() { return sysPrompt; }
    public void setSysPrompt(String sysPrompt) { this.sysPrompt = sysPrompt; }
    public String getWorkspacePath() { return workspacePath; }
    public void setWorkspacePath(String workspacePath) { this.workspacePath = workspacePath; }
    public String getStateStorePath() { return stateStorePath; }
    public void setStateStorePath(String stateStorePath) { this.stateStorePath = stateStorePath; }
    public String getSessionsPath() { return sessionsPath; }
    public void setSessionsPath(String sessionsPath) { this.sessionsPath = sessionsPath; }
    public String getSkillsPath() { return skillsPath; }
    public void setSkillsPath(String skillsPath) { this.skillsPath = skillsPath; }
    public String getRagBackendUrl() { return ragBackendUrl; }
    public void setRagBackendUrl(String ragBackendUrl) { this.ragBackendUrl = ragBackendUrl; }
    public int getMaxCachedAgents() { return maxCachedAgents; }
    public void setMaxCachedAgents(int maxCachedAgents) { this.maxCachedAgents = maxCachedAgents; }
    public int getMaxIters() { return maxIters; }
    public void setMaxIters(int maxIters) { this.maxIters = maxIters; }
    public int getCompactionTriggerMessages() { return compactionTriggerMessages; }
    public void setCompactionTriggerMessages(int compactionTriggerMessages) { this.compactionTriggerMessages = compactionTriggerMessages; }
    public int getCompactionKeepMessages() { return compactionKeepMessages; }
    public void setCompactionKeepMessages(int compactionKeepMessages) { this.compactionKeepMessages = compactionKeepMessages; }
    public boolean isEnablePlanMode() { return enablePlanMode; }
    public void setEnablePlanMode(boolean enablePlanMode) { this.enablePlanMode = enablePlanMode; }
    public boolean isEnableMetaTool() { return enableMetaTool; }
    public void setEnableMetaTool(boolean enableMetaTool) { this.enableMetaTool = enableMetaTool; }
    public boolean isEnableTaskList() { return enableTaskList; }
    public void setEnableTaskList(boolean enableTaskList) { this.enableTaskList = enableTaskList; }
    public Map<String, McpServerConfig> getMcpServers() { return mcpServers; }
    public void setMcpServers(Map<String, McpServerConfig> mcpServers) { this.mcpServers = mcpServers; }
    public java.util.List<String> getSkillPaths() { return skillPaths; }
    public void setSkillPaths(java.util.List<String> skillPaths) { this.skillPaths = skillPaths; }
}
