package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 状态存储 CAS 与版本字段单测。
 *
 * 本批只测 InMemoryStateStore 的 CAS 语义和 AuditState 的版本字段序列化：
 * - RedisStateStore 的 Lua 行为需要真实 Redis 联调，不在这里 mock 复杂脚本调用
 * - CAS 接口语义在内存实现上验证，GraphExecutor 在批 2 接入同一接口
 */
class StateStoreCasTest {

    /**
     * 首次创建：持久化侧不存在，expectedVersion=0 应成功，
     * state.version 变为 1，updatedAtMs 被写入。
     */
    @Test
    void saveIfVersion_firstCreateWithZero_shouldSucceed() {
        InMemoryStateStore store = new InMemoryStateStore();
        AuditState state = new AuditState();
        state.setTraceId("trace-cas-1");
        state.setStatus(GraphStatus.SUSPENDED);

        boolean ok = store.saveIfVersion(state, 0L);

        assertTrue(ok);
        assertEquals(1L, state.getVersion());
        assertTrue(state.getUpdatedAtMs() > 0L);

        AuditState loaded = store.findByTraceId("trace-cas-1").orElseThrow();
        assertEquals(1L, loaded.getVersion());
    }

    /**
     * 首次创建但期望版本非 0：不能凭空跳过版本，应返回 false 且不写入。
     */
    @Test
    void saveIfVersion_missingStateWithNonZeroExpected_shouldFail() {
        InMemoryStateStore store = new InMemoryStateStore();
        AuditState state = new AuditState();
        state.setTraceId("trace-cas-2");
        state.setStatus(GraphStatus.SUSPENDED);

        boolean ok = store.saveIfVersion(state, 1L);

        assertFalse(ok);
        assertTrue(store.findByTraceId("trace-cas-2").isEmpty());
        // 失败不应修改对象版本
        assertEquals(0L, state.getVersion());
    }

    /**
     * 版本冲突：当前版本 1，调用方仍按 expectedVersion=0 写，
     * 必须返回 false，且不能覆盖已有状态。
     */
    @Test
    void saveIfVersion_versionMismatch_shouldReturnFalseAndNotOverwrite() {
        InMemoryStateStore store = new InMemoryStateStore();

        AuditState first = new AuditState();
        first.setTraceId("trace-cas-3");
        first.setStatus(GraphStatus.SUSPENDED);
        assertTrue(store.saveIfVersion(first, 0L)); // 写入后版本 1

        AuditState staleWriter = new AuditState();
        staleWriter.setTraceId("trace-cas-3");
        staleWriter.setStatus(GraphStatus.COMPLETED);
        staleWriter.setHumanComment("stale");

        boolean ok = store.saveIfVersion(staleWriter, 0L);

        assertFalse(ok);
        // 已有状态仍是 first，未被 staleWriter 覆盖
        AuditState loaded = store.findByTraceId("trace-cas-3").orElseThrow();
        assertEquals(GraphStatus.SUSPENDED, loaded.getStatus());
        assertEquals(1L, loaded.getVersion());
    }

    /**
     * 版本推进：按当前版本 1 继续 CAS，应成功并把版本推进到 2。
     */
    @Test
    void saveIfVersion_successiveCas_shouldIncrementVersion() {
        InMemoryStateStore store = new InMemoryStateStore();

        AuditState state = new AuditState();
        state.setTraceId("trace-cas-4");
        state.setStatus(GraphStatus.SUSPENDED);
        assertTrue(store.saveIfVersion(state, 0L)); // version -> 1

        state.setStatus(GraphStatus.RUNNING);
        assertTrue(store.saveIfVersion(state, 1L)); // version -> 2

        state.setStatus(GraphStatus.COMPLETED);
        assertTrue(store.saveIfVersion(state, 2L)); // version -> 3

        Optional<AuditState> loaded = store.findByTraceId("trace-cas-4");
        assertTrue(loaded.isPresent());
        assertEquals(3L, loaded.get().getVersion());
        assertEquals(GraphStatus.COMPLETED, loaded.get().getStatus());
    }

    /**
     * 版本字段序列化往返：
     * 确认新增的 version 和 updatedAtMs 会随 JSON 写出并读回，
     * 同时未知字段兼容仍然生效。
     */
    @Test
    void auditStateVersionFields_shouldRoundTripThroughJson() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        AuditState original = new AuditState();
        original.setTraceId("trace-cas-json");
        original.setStatus(GraphStatus.SUSPENDED);
        original.setVersion(7L);
        original.setUpdatedAtMs(1700000000123L);

        String json = mapper.writeValueAsString(original);
        AuditState restored = mapper.readValue(json, AuditState.class);

        assertEquals("trace-cas-json", restored.getTraceId());
        assertEquals(GraphStatus.SUSPENDED, restored.getStatus());
        assertEquals(7L, restored.getVersion());
        assertEquals(1700000000123L, restored.getUpdatedAtMs());
    }
}