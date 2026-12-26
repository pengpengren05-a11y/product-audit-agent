package com.audit.agent.graph.engine;

import com.audit.agent.graph.edge.EdgeRouter;
import com.audit.agent.graph.node.AuditNode;

import java.util.Map;

/**
 * 有向图拓扑定义。它只是「结构描述」，不负责执行——执行在 GraphExecutor。
 *
 * 为什么把结构和执行分开：
 * - 结构（有哪些节点、哪些边）是配置，装配一次后不变
 * - 执行（怎么循环、怎么挂起、怎么持久化）是逻辑
 * 分开后换实现（比如换执行器）不影响拓扑配置。
 *
 * 注意：构造时做 Map.copyOf 防御外部修改，
 * 否则外部在装配后又 put 进去一个节点，会出现"看似装配了但行为不一致"的诡异问题。
 */
public class AuditGraph {

    /** 入口节点名。run() 时 currentNode 为空会从这里开始 */
    private final String entryNode;
    /** 节点名 -> 节点实例。节点名必须在配置里和路由返回的字符串一致 */
    private final Map<String, AuditNode> nodes;
    /** 节点名 -> 路由函数。每个执行完的节点都必须有对应路由，否则引擎抛异常 */
    private final Map<String, EdgeRouter> routers;

    public AuditGraph(String entryNode,
                      Map<String, AuditNode> nodes,
                      Map<String, EdgeRouter> routers) {
        if (entryNode == null || entryNode.isBlank()) {
            throw new IllegalArgumentException("entryNode 不能为空");
        }
        this.entryNode = entryNode;
        // copyOf 会拒绝 null 值，也拒绝 null key——这两者都是装配 bug，应该早失败
        this.nodes = nodes == null ? Map.of() : Map.copyOf(nodes);
        this.routers = routers == null ? Map.of() : Map.copyOf(routers);
    }

    public String getEntryNode() { return entryNode; }

    /**
     * 获取节点。返回 null 时由调用方（GraphExecutor）决定抛异常还是兜底，
     * 图本身不抛异常，保持"结构描述不参合执行决策"的边界。
     */
    public AuditNode getNode(String name) {
        return nodes.get(name);
    }

    /** 获取路由，同上 */
    public EdgeRouter getRouter(String name) {
        return routers.get(name);
    }
}