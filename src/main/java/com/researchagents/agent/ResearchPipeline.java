package com.researchagents.agent;

import com.researchagents.api.dto.AnalysisResult;
import com.researchagents.api.dto.PipelineResult;
import com.researchagents.api.dto.SearchResult;
import org.springframework.stereotype.Service;

/** Fixed two-step strategy: one search, then one analysis of its full output. */
@Service
public class ResearchPipeline {

    private final SearchAgent searchAgent;
    private final AnalysisAgent analysisAgent;

    public ResearchPipeline(SearchAgent searchAgent, AnalysisAgent analysisAgent) {
        this.searchAgent = searchAgent;
        this.analysisAgent = analysisAgent;
    }

    public PipelineResult run(String question) {
        SearchResult search = searchAgent.search(question);
        AnalysisResult analysis = analysisAgent.analyze(question, search);
        return new PipelineResult(search, analysis, search.usage().plus(analysis.usage()));
    }
}
