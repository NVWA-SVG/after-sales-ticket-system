package com.xhs.aftersales.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("agent_checkpoint")
public class AgentCheckpoint {
    @TableId(type = IdType.AUTO)
    private Long checkpointId;
    private Long ticketId;
    private String threadId;
    private String messagesJson;
    private String contextLayersJson;
    private String prefixHash;
    private Integer stateVersion;
    private Integer compactionEpoch;
    private BigDecimal cachedPrefixRatio;
    private Integer totalPromptBytes;
    private Integer cachedPromptBytes;
    private String pendingToolCallId;
    private String pendingToolName;
    private String pendingToolArgsJson;
    private String status;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Long getCheckpointId() { return checkpointId; }
    public void setCheckpointId(Long checkpointId) { this.checkpointId = checkpointId; }
    public Long getTicketId() { return ticketId; }
    public void setTicketId(Long ticketId) { this.ticketId = ticketId; }
    public String getThreadId() { return threadId; }
    public void setThreadId(String threadId) { this.threadId = threadId; }
    public String getMessagesJson() { return messagesJson; }
    public void setMessagesJson(String messagesJson) { this.messagesJson = messagesJson; }
    public String getContextLayersJson() { return contextLayersJson; }
    public void setContextLayersJson(String contextLayersJson) { this.contextLayersJson = contextLayersJson; }
    public String getPrefixHash() { return prefixHash; }
    public void setPrefixHash(String prefixHash) { this.prefixHash = prefixHash; }
    public Integer getStateVersion() { return stateVersion; }
    public void setStateVersion(Integer stateVersion) { this.stateVersion = stateVersion; }
    public Integer getCompactionEpoch() { return compactionEpoch; }
    public void setCompactionEpoch(Integer compactionEpoch) { this.compactionEpoch = compactionEpoch; }
    public BigDecimal getCachedPrefixRatio() { return cachedPrefixRatio; }
    public void setCachedPrefixRatio(BigDecimal cachedPrefixRatio) { this.cachedPrefixRatio = cachedPrefixRatio; }
    public Integer getTotalPromptBytes() { return totalPromptBytes; }
    public void setTotalPromptBytes(Integer totalPromptBytes) { this.totalPromptBytes = totalPromptBytes; }
    public Integer getCachedPromptBytes() { return cachedPromptBytes; }
    public void setCachedPromptBytes(Integer cachedPromptBytes) { this.cachedPromptBytes = cachedPromptBytes; }
    public String getPendingToolCallId() { return pendingToolCallId; }
    public void setPendingToolCallId(String pendingToolCallId) { this.pendingToolCallId = pendingToolCallId; }
    public String getPendingToolName() { return pendingToolName; }
    public void setPendingToolName(String pendingToolName) { this.pendingToolName = pendingToolName; }
    public String getPendingToolArgsJson() { return pendingToolArgsJson; }
    public void setPendingToolArgsJson(String pendingToolArgsJson) { this.pendingToolArgsJson = pendingToolArgsJson; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
