package com.audit.agent.rag;

import com.audit.agent.rag.model.RegulationChunk;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.bgesmallzhv15q.BgeSmallZhV15QuantizedEmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;

/**
 * 本地 BGE 中文量化向量模型 + 内存向量库的法规检索器。
 *
 * 设计边界：
 * - 启动时加载 rules-v2026.1.json 并向量化入库；
 *   加载失败直接抛 IllegalStateException 让应用启动失败，
 *   避免静默空知识库导致审核全部失准。
 * - 检索时用 Metadata Filter 强制限定 category 为“通用”或商品类目，
 *   防止跨类目误召回。
 * - 检索异常（运行期）由 RagRetrieveNode 捕获并置 ragFallback，不在这里吞。
 */
@Component
public class LocalEmbeddingRegulationRetriever implements RegulationRetriever {

    private static final Logger log = LoggerFactory.getLogger(LocalEmbeddingRegulationRetriever.class);

    private final ObjectMapper objectMapper;
    private final String ruleVersion;
    private final String rulesPath;

    private final EmbeddingModel embeddingModel;
    private final InMemoryEmbeddingStore<TextSegment> embeddingStore = new InMemoryEmbeddingStore<>();
    private final Set<String> knownCategories = new HashSet<>();

    public LocalEmbeddingRegulationRetriever(
            ObjectMapper objectMapper,
            @Value("${audit.rag.rule-version:v2026.1}") String ruleVersion,
            @Value("${audit.rag.rules-path:classpath:regulations/rules-v2026.1.json}") String rulesPath) {
        this.objectMapper = objectMapper;
        this.ruleVersion = ruleVersion;
        this.rulesPath = rulesPath;
        // 默认构造会从类路径加载量化模型文件；若你使用的版本需要传入 Path，按实际 API 调整
        this.embeddingModel = new BgeSmallZhV15QuantizedEmbeddingModel();
    }

    @PostConstruct
    public void init() {
        List<RegulationChunk> chunks = loadRules();
        for (RegulationChunk chunk : chunks) {

            knownCategories.add(chunk.category());

            TextSegment segment = TextSegment.from(
                    chunk.content(),
                    Metadata.from(Map.of(
                            "ruleId", chunk.ruleId(),
                            "lawName", chunk.lawName(),
                            "category", chunk.category(),
                            "ruleVersion", chunk.ruleVersion()
                    ))
            );

            Embedding embedding = embeddingModel.embed(segment.text()).content();
            embeddingStore.add(embedding, segment);
        }
        log.info("法规知识库加载完成: count={}, ruleVersion={}, path={}",
                chunks.size(), ruleVersion, rulesPath);
    }

    @Override
    public List<RegulationChunk> retrieve(String title, String description, String category, int topK) {
        String query = (title == null ? "" : title) + " " + (description == null ? "" : description);

        // 强制召回“通用”或当前商品类目；category 为空时只查“通用”
        List<String> categories = new ArrayList<>();
        categories.add("通用");
        if (category != null && !category.isBlank() && !"通用".equals(category)) {
            categories.add(category);
        }
        if (category != null && !category.isBlank() && !knownCategories.contains(category)) {
            log.warn("类目不在知识库覆盖范围: {}，本次仅检索通用法条", category);
        }


        Filter filter = MetadataFilterBuilder.metadataKey("category").isIn(categories);
        Embedding queryEmbedding = embeddingModel.embed(query).content();

        EmbeddingSearchRequest request = EmbeddingSearchRequest.builder()
                .queryEmbedding(queryEmbedding)
                .maxResults(Math.max(1, topK))
                .filter(filter)
                .build();

        List<EmbeddingMatch<TextSegment>> matches = embeddingStore.search(request).matches();
        List<RegulationChunk> result = new ArrayList<>();
        for (EmbeddingMatch<TextSegment> match : matches) {
            Metadata metadata = match.embedded().metadata();
            result.add(new RegulationChunk(
                    metadata.getString("ruleId"),
                    metadata.getString("lawName"),
                    metadata.getString("category"),
                    match.embedded().text(),
                    metadata.getString("ruleVersion")
            ));
        }
        return result;
    }

    @Override
    public String currentRuleVersion() {
        return ruleVersion;
    }

    private List<RegulationChunk> loadRules() {
        String path = rulesPath.startsWith("classpath:")
                ? rulesPath.substring("classpath:".length())
                : rulesPath;
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            List<RegulationChunk> chunks = objectMapper.readValue(
                    in, new TypeReference<List<RegulationChunk>>() {});
            if (chunks == null || chunks.isEmpty()) {
                throw new IllegalStateException("法规知识库为空: " + rulesPath);
            }
            return chunks;
        } catch (IOException e) {
            throw new IllegalStateException("加载法规知识库失败: " + rulesPath, e);
        }
    }
}