package com.audit.agent.graph.store;

import com.audit.agent.graph.state.AuditState;
import com.audit.agent.graph.state.GraphStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Redis 状态存储。
 *
 * 阶段 3：
 * - StringRedisTemplate + 显式 ObjectMapper，不用默认 JDK 序列化
 * - 分级 TTL：SUSPENDED 7 天；COMPLETED / FAILED 24 小时；其他 1 小时
 *
 * 阶段 4：
 * - 双 key CAS：dataKey = audit:state:{traceId}，verKey = audit:state:{traceId}:ver
 * - 两个 key 使用相同 hash tag {traceId}，保证 Redis Cluster 下多 key Lua 同槽执行
 * - 读取用 MGET 一次取回 ver 和 data，避免“旧 data + 新 ver”撕裂窗口
 * - 写入用 Lua 原子完成版本比较、写 data、写 ver、设置 TTL
 * - 任何异常路径都恢复调用方对象的 version/updatedAtMs，保证失败无副作用
 */
@Component
@ConditionalOnProperty(
        name = "audit.state-store.type",
        havingValue = "redis",
        matchIfMissing = true
)
public class RedisStateStore implements StateStore {

    private static final String DATA_KEY_PREFIX = "audit:state:";
    private static final String VERSION_KEY_SUFFIX = ":ver";

    private static final Duration TTL_SUSPENDED = Duration.ofDays(7);
    private static final Duration TTL_TERMINAL = Duration.ofHours(24);
    private static final Duration TTL_DEFAULT = Duration.ofHours(1);

    /**
     * CAS 写入脚本。
     *
     * KEYS[1] = 版本 key
     * KEYS[2] = 数据 key
     * ARGV[1] = expectedVersion
     * ARGV[2] = newVersion (expectedVersion + 1)
     * ARGV[3] = 待写入的 JSON
     * ARGV[4] = TTL 秒数
     *
     * 返回 1 表示成功，0 表示版本冲突或状态不一致。
     *
     * 关键保护：
     * - ver 缺失但 data 存在：视为不一致（可能来自 save() 两次 SET 崩溃），
     *   直接返回 0，不允许按“首次创建”放行，避免覆盖已有数据。
     * - ver 存在：必须严格等于 expectedVersion 才写入。
     * - data、ver、TTL 在同一个 Lua 中原子完成。
     */
    private static final DefaultRedisScript<Long> SAVE_IF_VERSION_SCRIPT =
            new DefaultRedisScript<>(
                    "local verKey = KEYS[1] " +
                            "local dataKey = KEYS[2] " +
                            "local expected = tonumber(ARGV[1]) " +
                            "local newVer = tonumber(ARGV[2]) " +
                            "local json = ARGV[3] " +
                            "local ttl = tonumber(ARGV[4]) " +
                            "local current = redis.call('GET', verKey) " +
                            "if current == false then " +
                            "  if redis.call('EXISTS', dataKey) == 1 then return 0 end " +
                            "  if expected ~= 0 then return 0 end " +
                            "else " +
                            "  if tonumber(current) ~= expected then return 0 end " +
                            "end " +
                            "redis.call('SET', dataKey, json, 'EX', ttl) " +
                            "redis.call('SET', verKey, newVer, 'EX', ttl) " +
                            "return 1",
                    Long.class
            );

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public RedisStateStore(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 无条件保存。
     *
     * 仅初始化使用：内部两次 SET 不是原子的，崩溃可能留下“data 有 ver 无”。
     * Lua CAS 已增加“ver 缺失但 data 存在则拒绝”的保护；
     * 正常状态推进必须使用 saveIfVersion，不能依赖本方法做并发覆盖。
     *
     * 注意：会同时写 dataKey 和 verKey，保证后续 saveIfVersion 有版本基准。
     */
    @Override
    public void save(AuditState state) {
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(state);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(
                    "AuditState 序列化失败, traceId=" + state.getTraceId(), e);
        }
        Duration ttl = ttlFor(state.getStatus());
        redisTemplate.opsForValue().set(dataKey(state.getTraceId()), json, ttl);
        redisTemplate.opsForValue().set(versionKey(state.getTraceId()),
                String.valueOf(state.getVersion()), ttl);
    }

    /**
     * Redis 版 CAS 保存。
     *
     * 执行前先在 Java 侧临时设置新版本号和 updatedAtMs 用于序列化；
     * 任何异常或 CAS 失败都在 finally 中恢复旧值，保证“失败无副作用”。
     */
    @Override
    public boolean saveIfVersion(AuditState state, long expectedVersion) {
        if (state == null || state.getTraceId() == null || state.getTraceId().isBlank()) {
            throw new IllegalArgumentException("保存状态时 traceId 不能为空");
        }

        long oldVersion = state.getVersion();
        long oldUpdatedAtMs = state.getUpdatedAtMs();
        long newVersion = expectedVersion + 1L;
        boolean success = false;

        try {
            // 临时设置新版本和时间用于序列化；任何异常或 CAS 失败都会在 finally 中恢复
            state.setVersion(newVersion);
            state.setUpdatedAtMs(System.currentTimeMillis());

            String json;
            try {
                json = objectMapper.writeValueAsString(state);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException(
                        "AuditState 序列化失败, traceId=" + state.getTraceId(), e);
            }

            long ttlSeconds = ttlFor(state.getStatus()).getSeconds();

            Long result = redisTemplate.execute(
                    SAVE_IF_VERSION_SCRIPT,
                    List.of(versionKey(state.getTraceId()), dataKey(state.getTraceId())),
                    String.valueOf(expectedVersion),
                    String.valueOf(newVersion),
                    json,
                    String.valueOf(ttlSeconds)
            );

            if (Long.valueOf(1L).equals(result)) {
                success = true;
                return true;
            }
            return false;
        } finally {
            if (!success) {
                // 失败无副作用：恢复调用方传入对象的旧版本和旧更新时间，
                // 防止 Redis 连接异常/序列化异常后调用方继续使用被污染的对象
                state.setVersion(oldVersion);
                state.setUpdatedAtMs(oldUpdatedAtMs);
            }
        }
    }

    @Override
    public Optional<AuditState> findByTraceId(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return Optional.empty();
        }

        // 用 MGET 单命令同时读取版本 key 和数据 key，保证版本与数据来自同一快照。
        // 两次 GET 会出现“读到旧 data + 新 ver”的撕裂窗口，随后 CAS 会被错误放行。
        List<String> values = redisTemplate.opsForValue().multiGet(
                List.of(versionKey(traceId), dataKey(traceId)));
        if (values == null || values.size() < 2) {
            return Optional.empty();
        }

        String ver = values.get(0);
        String json = values.get(1);
        if (json == null || json.isBlank()) {
            return Optional.empty();
        }
        if (ver == null || ver.isBlank()) {
            // data 存在但 ver 缺失：可能来自 save() 两次 SET 崩溃或旧数据。
            // 不默认 version=0，直接暴露数据不一致，交给运维/联调排查。
            throw new IllegalStateException(
                    "Redis 中状态版本缺失，数据与版本不一致, traceId=" + traceId);
        }

        try {
            AuditState state = objectMapper.readValue(json, AuditState.class);
            try {
                state.setVersion(Long.parseLong(ver));
            } catch (NumberFormatException e) {
                throw new IllegalStateException(
                        "Redis 中版本号非法, traceId=" + traceId + ", ver=" + ver, e);
            }
            return Optional.of(state);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(
                    "Redis 中状态反序列化失败, traceId=" + traceId, e);
        }
    }

    /**
     * 数据 key 使用 hash tag {traceId}，与版本 key 落在同一 slot。
     * 注意：这是阶段 4 对阶段 3 key 格式的修正；
     * 当前尚未真实 Redis 联调，可以直接统一为带 hash tag 的格式。
     */
    private String dataKey(String traceId) {
        return DATA_KEY_PREFIX + "{" + traceId + "}";
    }

    private String versionKey(String traceId) {
        return DATA_KEY_PREFIX + "{" + traceId + "}" + VERSION_KEY_SUFFIX;
    }

    private Duration ttlFor(GraphStatus status) {
        if (status == GraphStatus.SUSPENDED) {
            return TTL_SUSPENDED;
        }
        if (status == GraphStatus.COMPLETED || status == GraphStatus.FAILED) {
            return TTL_TERMINAL;
        }
        return TTL_DEFAULT;
    }
}