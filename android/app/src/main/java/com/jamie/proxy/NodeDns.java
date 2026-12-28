package com.jamie.proxy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 节点服务器域名预解析（隐藏逻辑，无设置项）。
 *
 * 真机证据：urltest 整组瞬时并发查节点域名时，系统 local DNS
 * 大面积 empty result，只有已连通节点的域名解析成功，表现为
 * 大量超时/延迟不准。根治办法不是调测速，而是启动/重载前用
 * 底层物理网络把节点域名先解析好，注入运行副本的 hosts DNS，
 * urltest 时零 DNS 查询；解析不出的回退 local+ipv4_only。
 *
 * 隐私：域名/IP 映射只放内存缓存，不落盘、不进日志；日志只记
 * total/resolved/fallback/ms 计数。
 */
final class NodeDns {
    private NodeDns() {}

    interface Resolver {
        List<String> resolve(String domain) throws Exception;
    }

    static final long TTL_MS = 30L * 60 * 1000;
    static final long NEGATIVE_TTL_MS = 60L * 1000;
    private static final long ATTEMPT_TIMEOUT_MS = 1800;
    private static final long HARD_CAP_MS = 20_000;
    private static final int CONCURRENCY = 8;

    static final class Stats {
        final int total;
        final int resolved;
        final int fallback;
        final long ms;
        final boolean pending;

        Stats(int total, int resolved, long ms, boolean pending) {
            this.total = total;
            this.resolved = resolved;
            this.fallback = Math.max(0, total - resolved);
            this.ms = ms;
            this.pending = pending;
        }

        String line() {
            return "node-dns total=" + total
                    + " resolved=" + resolved
                    + " fallback=" + fallback
                    + " ms=" + ms
                    + (pending ? " pending=1" : "");
        }
    }

    static final class Result {
        final Map<String, List<String>> hosts;
        final Stats stats;
        final CompletableFuture<Stats> completion;

        Result(Map<String, List<String>> hosts, Stats stats,
               CompletableFuture<Stats> completion) {
            this.hosts = hosts;
            this.stats = stats;
            this.completion = completion;
        }
    }

    private static final class Entry {
        List<String> ips = Collections.emptyList();
        String networkKey = "";
        long expiresAt;
        long negativeUntil;
    }

    private static final ConcurrentHashMap<String, Entry> CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, AtomicInteger>
            FAILURE_COUNTS = new ConcurrentHashMap<>();
    private static volatile Stats lastStats =
            new Stats(0, 0, 0, false);

    static Stats lastStats() {
        return lastStats;
    }

    static String failureCountsLine() {
        if (FAILURE_COUNTS.isEmpty()) return "node-dns failures none";
        List<String> keys = new ArrayList<>(FAILURE_COUNTS.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder("node-dns failures");
        for (String k : keys) {
            sb.append(' ').append(k).append('=')
                    .append(FAILURE_COUNTS.get(k).get());
        }
        return sb.toString();
    }

    static void noteFailure(String category) {
        FAILURE_COUNTS.computeIfAbsent(category,
                k -> new AtomicInteger()).incrementAndGet();
    }

    /** 测试/网络彻底变化时清缓存（生产网络切换保留旧 IP 兜底，
     *  靠 networkKey 不匹配触发刷新，不主动清）。 */
    static void clearCacheForTest() {
        CACHE.clear();
        FAILURE_COUNTS.clear();
        lastStats = new Stats(0, 0, 0, false);
    }

    static String normalize(String domain) {
        if (domain == null) return "";
        String d = domain.trim().toLowerCase(Locale.ROOT);
        while (d.endsWith(".")) d = d.substring(0, d.length() - 1);
        return d;
    }

    static boolean isIpv4(String s) {
        if (s == null) return false;
        String[] parts = s.trim().split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return false;
            for (int i = 0; i < p.length(); i++) {
                if (!Character.isDigit(p.charAt(i))) return false;
            }
            try {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private static List<String> sanitize(List<String> raw) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (raw != null) {
            for (String ip : raw) {
                if (ip != null && isIpv4(ip.trim())) out.add(ip.trim());
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * 预解析一组节点域名。waitMs 内等结果（启动上限），超时先
     * 返回已有缓存/已解析部分，后台继续补齐并完成 completion。
     * 永不抛异常：全失败也返回空 hosts，调用方回退 local。
     */
    static Result prepare(List<String> domains, String networkKey,
                          Resolver resolver, long waitMs) {
        return prepare(domains, networkKey, resolver, waitMs,
                System.currentTimeMillis());
    }

    static Result prepare(List<String> domains, String networkKey,
                          Resolver resolver, long waitMs, long nowMs) {
        long start = System.currentTimeMillis();
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        if (domains != null) {
            for (String d : domains) {
                String n = normalize(d);
                if (!n.isEmpty()) unique.add(n);
            }
        }
        Map<String, List<String>> hosts = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        String key = networkKey == null ? "" : networkKey;
        for (String d : unique) {
            Entry e = CACHE.get(d);
            if (e != null && !e.ips.isEmpty()
                    && key.equals(e.networkKey)
                    && nowMs < e.expiresAt) {
                hosts.put(d, new ArrayList<>(e.ips));
            } else if (e != null && e.ips.isEmpty()
                    && key.equals(e.networkKey)
                    && nowMs < e.negativeUntil) {
                // 近期刚失败：短期负缓存，避免每次 prepare 重打
            } else {
                missing.add(d);
            }
        }
        if (missing.isEmpty() || resolver == null) {
            if (resolver == null && !missing.isEmpty()) {
                // 无物理网络：保留旧缓存 IP 兜底（若有）
                for (String d : missing) {
                    Entry e = CACHE.get(d);
                    if (e != null && !e.ips.isEmpty()) {
                        hosts.put(d, new ArrayList<>(e.ips));
                    }
                }
                noteFailure("no-network");
            }
            Stats stats = new Stats(unique.size(), hosts.size(),
                    System.currentTimeMillis() - start, false);
            lastStats = stats;
            return new Result(hosts, stats,
                    CompletableFuture.completedFuture(stats));
        }

        Coordinator coordinator = new Coordinator(
                unique, missing, hosts, key, resolver, start);
        Thread thread = new Thread(coordinator, "node-dns-prepare");
        thread.setDaemon(true);
        thread.start();
        if (waitMs > 0) {
            try {
                coordinator.done.await(waitMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Map<String, List<String>> snapshot = coordinator.snapshot();
        Stats stats = new Stats(unique.size(), snapshot.size(),
                System.currentTimeMillis() - start,
                !coordinator.completion.isDone());
        if (!stats.pending) lastStats = stats;
        return new Result(snapshot, stats, coordinator.completion);
    }

    private static final class Coordinator implements Runnable {
        final Set<String> all;
        final List<String> queue;
        final Map<String, List<String>> hosts;
        final String networkKey;
        final Resolver resolver;
        final long startMs;
        final CompletableFuture<Stats> completion =
                new CompletableFuture<>();
        final java.util.concurrent.CountDownLatch done =
                new java.util.concurrent.CountDownLatch(1);

        Coordinator(Set<String> all, List<String> missing,
                    Map<String, List<String>> hosts, String networkKey,
                    Resolver resolver, long startMs) {
            this.all = all;
            this.queue = new ArrayList<>(missing);
            this.hosts = new LinkedHashMap<>(hosts);
            this.networkKey = networkKey;
            this.resolver = resolver;
            this.startMs = startMs;
        }

        synchronized Map<String, List<String>> snapshot() {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> e : hosts.entrySet()) {
                copy.put(e.getKey(), new ArrayList<>(e.getValue()));
            }
            return copy;
        }

        private synchronized void putHost(String domain,
                                          List<String> ips) {
            hosts.put(domain, new ArrayList<>(ips));
        }

        @Override public void run() {
            ExecutorService pool = Executors.newFixedThreadPool(
                    CONCURRENCY, daemonFactory());
            try {
                Map<String, Attempt> inflight = new LinkedHashMap<>();
                Map<String, Integer> attempts =
                        new java.util.HashMap<>();
                long hardDeadline = startMs + HARD_CAP_MS;
                while ((!queue.isEmpty() || !inflight.isEmpty())
                        && System.currentTimeMillis() < hardDeadline) {
                    while (!queue.isEmpty()
                            && inflight.size() < CONCURRENCY) {
                        String domain = queue.remove(0);
                        attempts.merge(domain, 1, Integer::sum);
                        // 统一防护提交（Box.trySubmit）：被拒
                        // 返回 null，按失败收尾不丢域名
                        Future<List<String>> future = Box.trySubmit(
                                pool, () -> resolver.resolve(domain));
                        if (future == null) {
                            finishFailure(domain, "rejected");
                            continue;
                        }
                        inflight.put(domain, new Attempt(future,
                                System.currentTimeMillis()));
                    }
                    boolean progressed = false;
                    long now = System.currentTimeMillis();
                    java.util.Iterator<Map.Entry<String, Attempt>> it =
                            inflight.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<String, Attempt> en = it.next();
                        String domain = en.getKey();
                        Attempt attempt = en.getValue();
                        if (attempt.future.isDone()) {
                            it.remove();
                            progressed = true;
                            List<String> ips = Collections.emptyList();
                            String failure = null;
                            try {
                                ips = sanitize(attempt.future.get());
                                if (ips.isEmpty()) failure = "empty";
                            } catch (Exception e) {
                                failure = classify(e);
                            }
                            if (!ips.isEmpty()) {
                                Entry entry = new Entry();
                                entry.ips = ips;
                                entry.networkKey = networkKey;
                                entry.expiresAt = System
                                        .currentTimeMillis() + TTL_MS;
                                CACHE.put(domain, entry);
                                putHost(domain, ips);
                            } else if (!retry(domain, attempts, queue)) {
                                finishFailure(domain, failure);
                            }
                        } else if (now - attempt.startedAt
                                > ATTEMPT_TIMEOUT_MS) {
                            it.remove();
                            progressed = true;
                            attempt.future.cancel(true);
                            if (!retry(domain, attempts, queue)) {
                                finishFailure(domain, "timeout");
                            }
                        }
                    }
                    if (!progressed) {
                        try { Thread.sleep(10); }
                        catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                // 硬上限未完成的：记超时、旧缓存兜底
                for (String domain : new ArrayList<>(queue)) {
                    finishFailure(domain, "timeout");
                }
                for (Map.Entry<String, Attempt> en
                        : inflight.entrySet()) {
                    en.getValue().future.cancel(true);
                    finishFailure(en.getKey(), "timeout");
                }
            } finally {
                pool.shutdownNow();
                Stats stats = new Stats(all.size(), snapshot().size(),
                        System.currentTimeMillis() - startMs, false);
                lastStats = stats;
                completion.complete(stats);
                done.countDown();
            }
        }

        private boolean retry(String domain,
                              Map<String, Integer> attempts,
                              List<String> queue) {
            if (attempts.getOrDefault(domain, 0) < 2
                    && System.currentTimeMillis() - startMs
                            < HARD_CAP_MS - ATTEMPT_TIMEOUT_MS) {
                queue.add(0, domain);
                return true;
            }
            return false;
        }

        private void finishFailure(String domain, String category) {
            noteFailure(category == null ? "other" : category);
            Entry old = CACHE.get(domain);
            if (old != null && !old.ips.isEmpty()) {
                // 刷新失败保留旧 IP 兜底，不因一次解析失败断节点
                putHost(domain, old.ips);
                old.negativeUntil = System.currentTimeMillis()
                        + NEGATIVE_TTL_MS;
                CACHE.put(domain, old);
            } else {
                Entry entry = new Entry();
                entry.networkKey = networkKey;
                entry.negativeUntil = System.currentTimeMillis()
                        + NEGATIVE_TTL_MS;
                CACHE.put(domain, entry);
            }
        }

        private String classify(Exception e) {
            Throwable cause = e;
            while (cause.getCause() != null) cause = cause.getCause();
            String name = cause.getClass().getSimpleName();
            if (name.contains("UnknownHost")) return "unknown-host";
            if (name.contains("Timeout")) return "timeout";
            return "other";
        }
    }

    private static final class Attempt {
        final Future<List<String>> future;
        final long startedAt;

        Attempt(Future<List<String>> future, long startedAt) {
            this.future = future;
            this.startedAt = startedAt;
        }
    }

    private static ThreadFactory daemonFactory() {
        AtomicInteger seq = new AtomicInteger();
        return runnable -> {
            Thread t = new Thread(runnable,
                    "node-dns-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
