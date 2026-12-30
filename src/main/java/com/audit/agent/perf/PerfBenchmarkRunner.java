package com.audit.agent.perf;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 独立压测入口，不标注 @Test，避免 mvn test 误触发。
 *
 * 运行前置：
 * 1. 应用以 perf profile 启动：
 *    SPRING_PROFILES_ACTIVE=perf DEEPSEEK_API_KEY=dummy mvn spring-boot:run
 * 2. Redis 可用（本机 local-redis 或 docker-compose 的 audit-redis）
 * 3. 在 IDE 中直接运行本类 main
 *
 * 注意：模板使用 {PID} 占位符 + replace，不用 formatted()，
 * 否则 description 中的 "100%棉" 的 % 会被当成格式转换符导致 UnknownFormatConversionException。
 */
public class PerfBenchmarkRunner {

    private static final String DEFAULT_URL = "http://localhost:8080/api/product-audit";
    private static final int WARMUP_COUNT = 10;
    private static final int CONCURRENT_REQUESTS = 500;

    private static final String PAYLOAD_TEMPLATE = """
            {"productId":"{PID}","title":"纯棉短袖T恤","description":"100%棉，舒适透气，适合日常穿着。","category":"服装","price":69.0}
            """;

    public static void main(String[] args) throws Exception {
        String url = args.length > 0 ? args[0] : DEFAULT_URL;
        System.out.printf("Target: %s, warmup=%d, concurrent=%d%n",
                url, WARMUP_COUNT, CONCURRENT_REQUESTS);

        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        // 预热，建立连接、触发类加载
        for (int i = 0; i < WARMUP_COUNT; i++) {
            sendOne(client, url, "warmup-" + i);
        }
        System.out.println("Warmup done.");

        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch ready = new CountDownLatch(CONCURRENT_REQUESTS);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(CONCURRENT_REQUESTS);

        AtomicInteger success = new AtomicInteger();
        AtomicInteger failure = new AtomicInteger();
        List<Long> latencies = Collections.synchronizedList(new ArrayList<>());

        long startNanos;
        try {
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                final int idx = i;
                executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                        long t0 = System.nanoTime();
                        boolean ok = sendOne(client, url, "perf-" + idx);
                        long costMs = (System.nanoTime() - t0) / 1_000_000;
                        latencies.add(costMs);
                        if (ok) {
                            success.incrementAndGet();
                        } else {
                            failure.incrementAndGet();
                        }
                    } catch (Exception e) {
                        failure.incrementAndGet();
                        if (failure.get() <= 5) {
                            System.err.println("request failed: " + e.getMessage());
                        }
                    } finally {
                        done.countDown();
                    }
                });
            }

            ready.await();
            startNanos = System.nanoTime();
            start.countDown();
            done.await(120, TimeUnit.SECONDS);
        } finally {
            executor.shutdownNow();
        }

        long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
        double qps = totalMs == 0 ? 0 : CONCURRENT_REQUESTS * 1000.0 / totalMs;

        List<Long> sorted = new ArrayList<>(latencies);
        Collections.sort(sorted);

        System.out.println("========== RESULT ==========");
        System.out.printf("total=%d ms%n", totalMs);
        System.out.printf("qps=%.2f%n", qps);
        System.out.printf("success=%d failure=%d%n", success.get(), failure.get());
        System.out.printf("P50=%d ms  P95=%d ms  P99=%d ms%n",
                percentile(sorted, 50), percentile(sorted, 95), percentile(sorted, 99));
    }

    private static boolean sendOne(HttpClient client, String url, String id) {
        String pid = "perf-" + Math.abs(id.hashCode());
        String body = PAYLOAD_TEMPLATE.replace("{PID}", pid);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        try {
            HttpResponse<String> response = client.send(
                    request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                System.err.println("non-200: " + response.statusCode() + " body=" + response.body());
                return false;
            }
            return true;
        } catch (Exception e) {
            System.err.println("send error: " + e);
            return false;
        }
    }

    private static long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) {
            return -1;
        }
        int index = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        if (index < 0) {
            index = 0;
        }
        if (index >= sorted.size()) {
            index = sorted.size() - 1;
        }
        return sorted.get(index);
    }
}