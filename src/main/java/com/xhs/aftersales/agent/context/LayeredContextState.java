package com.xhs.aftersales.agent.context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class LayeredContextState {

    private int compactionEpoch = 0;
    private int stateVersion = 0;
    private String layer3UserEnv = "";
    private String layer4CompactionSummary = "";
    private String layer5InitialSnapshot = "";
    private List<String> layer6AppendOnlyHistory = new ArrayList<>();
    private Map<String, Object> lastCommittedState = new LinkedHashMap<>();
    private String lastRenderedPrompt = "";
    private String lastPrefixHash = "";

    public int getCompactionEpoch() { return compactionEpoch; }
    public void setCompactionEpoch(int compactionEpoch) { this.compactionEpoch = compactionEpoch; }

    public int getStateVersion() { return stateVersion; }
    public void setStateVersion(int stateVersion) { this.stateVersion = stateVersion; }

    public String getLayer3UserEnv() { return layer3UserEnv; }
    public void setLayer3UserEnv(String layer3UserEnv) { this.layer3UserEnv = layer3UserEnv; }

    public String getLayer4CompactionSummary() { return layer4CompactionSummary; }
    public void setLayer4CompactionSummary(String layer4CompactionSummary) { this.layer4CompactionSummary = layer4CompactionSummary; }

    public String getLayer5InitialSnapshot() { return layer5InitialSnapshot; }
    public void setLayer5InitialSnapshot(String layer5InitialSnapshot) { this.layer5InitialSnapshot = layer5InitialSnapshot; }

    public List<String> getLayer6AppendOnlyHistory() { return layer6AppendOnlyHistory; }
    public void setLayer6AppendOnlyHistory(List<String> layer6AppendOnlyHistory) {
        this.layer6AppendOnlyHistory = layer6AppendOnlyHistory != null ? layer6AppendOnlyHistory : new ArrayList<>();
    }

    public Map<String, Object> getLastCommittedState() { return lastCommittedState; }
    public void setLastCommittedState(Map<String, Object> lastCommittedState) {
        this.lastCommittedState = lastCommittedState != null ? lastCommittedState : new LinkedHashMap<>();
    }

    public String getLastRenderedPrompt() { return lastRenderedPrompt; }
    public void setLastRenderedPrompt(String lastRenderedPrompt) {
        this.lastRenderedPrompt = lastRenderedPrompt != null ? lastRenderedPrompt : "";
    }

    public String getLastPrefixHash() { return lastPrefixHash; }
    public void setLastPrefixHash(String lastPrefixHash) {
        this.lastPrefixHash = lastPrefixHash != null ? lastPrefixHash : "";
    }
}
