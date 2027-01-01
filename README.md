# 商品内容合规审核 Agent

把商品文案送进一条**可控、可恢复**的审核流水线：机器能自己给结论，遇到不确定就停下来等人，人给完结论能接着跑完，且多个实例同时恢复不会双写。

> **项目定位**：个人学习项目（Demo），非生产系统。用途是把「Agent 编排、状态持久化、故障恢复、RAG 引用溯源」这四类工程问题各走通一遍，每一处都留下可复现的验证数据和被明确放弃的方案。

---

## 为什么不是「调个 LLM 出结论」

直接让模型判「这段文案违不违规」，在真实业务里过不了三关：

| 问题 | 本项目的处理 |
|---|---|
| 模型会漏判硬违规词 | DFA 规则引擎前置拦截，命中即拒，不过模型 |
| 模型给出结论但没把握 | 置信度低于阈值不自动放行，挂起等人工 |
| 挂起后进程重启就丢了 | 状态外置到 Redis，按 traceId 可恢复 |
| 多个实例同时点「同意」 | 分布式锁 + 版本号 CAS，只会有一个成功 |
| 模型说了但引错法条 | RAG 召回真实法规，引用 ID 做合法性校验，带 ruleVersion |

---

## 架构

```mermaid
flowchart TD
    A["rule_check<br/>DFA 敏感词初筛"] -->|命中| F["final_decision<br/>直接拒绝"]
    A -->|未命中| B["rag_retrieve<br/>BGE 本地向量召回法规"]
    B --> C["llm_evaluate<br/>DeepSeek 判定 + 引用法条"]
    C --> D{"confidence_gate<br/>置信度 ≥ 0.75 且未降级？"}
    D -->|是| F
    D -->|否| E["human_review<br/>挂起，落 Redis"]
    E -->|人工结论| F
    F --> G(["END"])
```

六个节点，每个只做一件事，路由条件全部可在 `AuditGraphConfig` 一处读到：

| 节点 | 职责 | 关键设计 |
|---|---|---|
| `rule_check` | DFA 多模式串匹配敏感词 | 命中即短路，省掉一次 LLM 调用 |
| `rag_retrieve` | 本地 BGE 向量模型召回法规 | 空召回 → 置 `ragFallback`，转人工而非硬编结论 |
| `llm_evaluate` | 调 DeepSeek 输出判定 + 引用 | `maxRetries(0)`，失败立即降级，不叠加超时 |
| `confidence_gate` | 唯一的分流点 | 置信度/降级/模型自认 MANUAL 任一成立即转人工 |
| `human_review` | 挂起，等人工 | 状态落 Redis，`resume` 从这里继续 |
| `final_decision` | 汇总定稿 | 记录 `finalSource`，标明结论来自规则、模型还是人 |

---

## 四个值得说的实现

### 1. Redis 状态：双 Key + Lua 原子 CAS

单 Key 存 JSON 时，版本号和业务数据分两次 `SET`，中间崩溃会出现「新版本号 + 旧数据」，或并发下「后写覆盖先写」。这里的做法：

- `audit:state:{traceId}` 存数据，`audit:state:{traceId}:ver` 存版本号
- 两个 Key 共用同一个 hash tag `{traceId}`，保证 Redis Cluster 下落同一个槽，Lua 才能原子执行多 Key 操作
- 读取用 `MGET` 一次取回 ver + data，消除「旧 data + 新 ver」的撕裂窗口
- 写入用 Lua 一次完成**版本比较 → 写 data → 写 ver → 设 TTL**
- `ver` 缺失但 `data` 存在 → 判定不一致，直接拒绝写入，不按「首次创建」放行（这是防止覆盖已有数据的关键一行）
- 任何失败路径都会把调用方对象的 `version`/`updatedAtMs` 回滚，保证「失败无副作用」

TTL 分级：`SUSPENDED` 7 天、终态 24 小时、其余 1 小时。

### 2. 中断恢复：锁只是第一道，版本号才是兜底

`resume` 用 Redis 分布式锁，但锁有 TTL。锁过期而两个请求都在跑，锁就失去了保护作用 —— 所以真正的正确性由 `version` 的 CAS 保证：读出来的状态版本是 N，回写必须仍为 N，否则 409。

两层的关系是：**锁负责让并发请求别挤在一起（性能与体验），CAS 负责让结果一定正确（正确性）**。锁失效时，CAS 仍然拦得住。

已验证的三组场景：

| 场景 | 结果 |
|---|---|
| 单实例正常 resume | 200，version 1 → 2 |
| 重复 resume 同一工单 | 409，version 不变 |
| 双实例并发 resume | 恰好 1 个 200、1 个 409，version 只 +1 |
| 双 Key TTL 一致性 | data 与 ver 均为 604800s |

### 3. RAG 引用溯源：不只召回，还要验真

- 本地跑 `bge-small-zh-v1.5-q`（ONNX），不依赖外部 Embedding 服务，离线可用
- 法规库 `rules-v2026.1.json` 共 12 条，带 `ruleVersion`，结论可追溯到具体版本
- 模型返回的引用 ID 会与召回结果做**交集校验**，编造的法条 ID 直接被丢弃
- 响应里返回 `citedRules`（ruleId + 法条名），人能看到「凭什么这么判」

**top-k 是实测定的，不是拍的**：`top-k=3` 时会截掉类目法条（美妆品类漏引 `AD_LAW_28_MED`），改 6 后引用补全，总耗时 3929ms vs 3975ms，无可观测退化。这个依据写在 `application.yml` 的注释里，知识库扩容后必须改回截断，靠多路召回 + 重排解决。

### 4. 虚拟线程：只优化 I/O，不加速 CPU

这不是「开了就快」，实测边界很清楚。

**实验设置**：8 核、OpenJDK 21.0.10、Spring Boot 3.3.5，500 并发用 `CountDownLatch` 一次齐发，warmup 10 次。LLM 用 300ms sleep 的桩（隔离网络抖动），BGE 走**真实 ONNX 推理**，Redis 真实读写。

| 指标 | 平台线程<br/>`tomcat.threads.max=50` | 虚拟线程<br/>`spring.threads.virtual=true` | 变化 |
|---|---|---|---|
| 总耗时 | 3293 ms | 1477 ms | — |
| 吞吐 | 151.84 req/s | 338.52 req/s | **2.23×** |
| P50 | 1546 ms | 649 ms | −58.0% |
| P95 | 2974 ms | 950 ms | −68.1% |
| P99 | 2998 ms | 1067 ms | −64.4% |
| 成功 / 失败 | 500 / 0 | 500 / 0 | — |

两个可以拿出去讲的数：

1. **对照组 3293ms ≈ 理论值 50 线程 × 10 轮 × 300ms = 3000ms**。几乎精确命中，证明瓶颈就是平台线程数，不是别的东西。
2. **实验组 1477ms 远高于理论值 300ms**。差额约 1.1s 来自 CPU 密集的 BGE ONNX（8 核争抢）+ Redis + JSON 序列化 —— 这部分虚拟线程帮不上忙，实证了「虚拟线程只解决 I/O 阻塞，不加速 CPU」。

P95 改善幅度大于 P50，说明收益主要来自消除排队。

> 数据来源：`logs/perf-control-result.txt`、`logs/perf-virtual-result.txt`、`logs/perf-ab-comparison.json`。线程名 `nio-8080-exec-1` → `tomcat-handler-0` 是虚拟线程生效的直接证据。

---

## 快速开始

### 方式一：Docker Compose

```bash
# 必须提供 Key，否则 compose 直接拒绝启动（Fail-Fast，避免容器起来了才 401）
export DEEPSEEK_API_KEY=sk-xxxx
docker compose up --build
```

### 方式二：本地运行

```bash
# Redis 需先就绪（本地 6379 或 docker compose up audit-redis）
export DEEPSEEK_API_KEY=sk-xxxx
mvn spring-boot:run
```

健康检查：`GET http://localhost:8080/actuator/health`

---

## API

### 提交审核

```bash
curl -X POST http://localhost:8080/api/product-audit \
  -H "Content-Type: application/json" \
  -d '{"productId":"P1001","title":"美白霜","description":"三天见效，全网最低价","category":"美妆","price":99.0}'
```

```json
{
  "traceId": "9f2a...",
  "decision": "MANUAL",
  "source": "LLM",
  "hitWords": [],
  "reason": "宣称功效但无备案，置信度不足",
  "status": "SUSPENDED",
  "executionPath": ["rule_check","rag_retrieve","llm_evaluate","confidence_gate","human_review"],
  "ruleVersion": "v2026.1",
  "citedRules": [{"ruleId":"AD_LAW_28_MED","lawName":"广告法"}]
}
```

`status` 有两种可能：`COMPLETED`（直接出结论）或 `SUSPENDED`（挂起等人工）。调用方必须检查它。

### 人工复核恢复

```bash
curl -X POST http://localhost:8080/api/product-audit/9f2a.../resume \
  -H "Content-Type: application/json" \
  -d '{"decision":"REJECT","comment":"功效宣称无依据","reviewerId":"u001"}'
```

错误语义分得很清楚：

| 状态码 | 含义 | 调用方该怎么办 |
|---|---|---|
| 400 | 参数非法 / traceId 不存在 | 重试无意义 |
| 409 | 抢锁失败 / 当前状态不是 `SUSPENDED` | 刷新状态后再决定 |

---

## 测试

```bash
mvn test    # 28 个用例
```

覆盖的关键场景：CAS 版本冲突、双实例并发 resume、状态 JSON 前后版本兼容、置信度路由边界、LLM 幻觉引用剔除、降级路径。

---

## 走过的阶段

| Tag | 阶段 | 内容 |
|---|---|---|
| `v1.0-phase1-mvp` | 1 | DFA 规则初筛 + DeepSeek 评估 + Fail-Safe 降级 |
| `v3.0-phase3-redis` | 3 | Redis 状态持久化 + 分布式锁 + 版本 CAS |
| `v4.0-phase4-rag` | 4 | 法规 RAG + 引用溯源 + ruleVersion |
| `v5.0-phase5-vt-docker` | 5 | 虚拟线程 A/B 实测 + Docker 化 |

---

## 已知边界（明确没做的）

写清楚哪些没做、为什么不做，比声称「完整」更可信：

- **锁 TTL 过期后的双写**：靠 CAS 兜底不会写坏数据，但「两个请求都拿到锁」的极端时序未做故障注入验证（需要人为暂停线程，Demo 定位下主动跳过）
- **故障注入未做**：Redis 宕机、LLM 超时、checkpoint 卡死三类场景目前只有代码路径，没有实测数据
- **规则库只有 12 条**：够验证流程，不够覆盖真实品类；扩容后 top-k 必须改回截断
- **无鉴权**：`reviewerId` 只是字段，没做身份校验
- **单机部署验证**：双实例并发只是在同机多进程下验证，没有跨主机网络分区场景
- **没有评测集**：RAG 召回质量靠人工抽查，未做 Recall@K / NDCG

---

## 技术栈

Java 21（record / sealed / 虚拟线程）· Spring Boot 3.3.5 · LangChain4j 1.8.0 · DeepSeek（OpenAI 兼容）· Redis（Lettuce）· bge-small-zh-v1.5-q（ONNX 本地推理）· Docker
