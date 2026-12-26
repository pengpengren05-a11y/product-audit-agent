package com.audit.agent.engine.rule.impl;


import com.audit.agent.engine.rule.RuleEngineService;
import com.audit.agent.model.response.RuleCheckResult;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 基于 DFA（确定有限状态自动机）前缀树的敏感词规则引擎。
 *
 * 流程：
 * 1. 清洗输入（去 HTML、去零宽字符、全角转半角、小写化）
 * 2. 在 DFA 上扫描，收集命中的敏感词
 *
 * 内置词库是阶段 1 MVP 的最小集合，不是完整合规词库；
 * 生产环境应改为外部配置/词库热加载，并保留版本与审计记录。
 */
@Service
public class DfaRuleEngineImpl implements RuleEngineService {

    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    // 零宽空格、零宽非连接符、零宽连接符、BOM 等不可见字符
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200D\\uFEFF\\u2060]");

    private final DfaNode root;

    public DfaRuleEngineImpl() {
        this.root = new DfaNode();
        // 阶段 1 最小内置词库；不宣称覆盖全部违规场景
        insert("全网第一");
        insert("国家级");
        insert("根治");
        insert("抗癌");
        insert("最高级");
        insert("最佳");
        insert("第一品牌");
        insert("绝对");
        insert("永不复发");
        insert("包治百病");
    }

    @Override
    public RuleCheckResult check(String title, String description) {
        String normalized = normalize(title + " " + description);
        List<String> hits = match(normalized);
        if (hits.isEmpty()) {
            return RuleCheckResult.pass();
        }
        return RuleCheckResult.block(hits);
    }

    /**
     * 文本标准化。顺序有讲究：
     * 先去 HTML 标签，再去零宽字符，再全角转半角，最后小写化。
     */
    private String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = HTML_TAG.matcher(raw).replaceAll(" ");
        s = INVISIBLE.matcher(s).replaceAll("");
        s = fullWidthToHalfWidth(s);
        s = s.replaceAll("[\\s\\p{P}]", ""); // <-- 加在这里：剔除所有空白符和标点符号
        return s.toLowerCase();
    }

    private String fullWidthToHalfWidth(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 12288) {                 // 全角空格
                sb.append(' ');
            } else if (c >= 65281 && c <= 65374) { // 全角 ASCII
                sb.append((char) (c - 65248));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void insert(String word) {
        DfaNode node = root;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            node = node.children.computeIfAbsent(c, k -> new DfaNode());
        }
        node.word = word;
    }

    /**
     * 标准 DFA 扫描：外层遍历每个字符作为起点，内层沿前缀树推进。
     * 命中后继续尝试更长词，避免只报短词。
     */
    private List<String> match(String text) {
        List<String> hits = new ArrayList<>();
        for (int i = 0; i < text.length(); i++) {
            DfaNode node = root;
            for (int j = i; j < text.length(); j++) {
                char c = text.charAt(j);
                node = node.children.get(c);
                if (node == null) {
                    break;
                }
                if (node.word != null && !hits.contains(node.word)) {
                    hits.add(node.word);
                }
            }
        }
        return hits;
    }

    private static final class DfaNode {
        private final Map<Character, DfaNode> children = new HashMap<>();
        private String word;
    }
}