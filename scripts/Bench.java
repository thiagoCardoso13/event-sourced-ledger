import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

/** Load generator: java scripts/Bench.java <mode> <baseUrl> <requests> <concurrency>. Prints one JSON object. */
public class Bench {

    static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    static String base;

    public static void main(String[] args) throws Exception {
        String mode = args[0];
        base = args[1];
        int requests = Integer.parseInt(args[2]);
        int concurrency = Integer.parseInt(args[3]);

        // "spread": deposits over 200 accounts. "hot": every deposit on one account.
        int accounts = mode.equals("spread") ? 200 : 1;
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < accounts; i++) {
            UUID id = UUID.randomUUID();
            ids.add(id);
            send("/accounts", "{\"accountId\":\"" + id + "\",\"owner\":\"Bench\",\"overdraftLimit\":0}");
        }
        run(requests, concurrency, i -> "/accounts/" + ids.get(i % ids.size()) + "/deposits");
    }

    static void run(int requests, int concurrency, IntFunction<String> path) throws Exception {
        var latencies = new ConcurrentLinkedQueue<Long>();
        var next = new AtomicInteger();
        var failures = new AtomicInteger();
        long start = System.nanoTime();
        try (var pool = Executors.newFixedThreadPool(concurrency)) {
            for (int worker = 0; worker < concurrency; worker++) {
                pool.submit(() -> {
                    for (int i = next.getAndIncrement(); i < requests; i = next.getAndIncrement()) {
                        long sent = System.nanoTime();
                        try {
                            if (send(path.apply(i), "{\"amount\":1}") != 201) {
                                failures.incrementAndGet();
                            }
                        } catch (Exception e) {
                            failures.incrementAndGet();
                        }
                        latencies.add(System.nanoTime() - sent);
                    }
                });
            }
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        var sorted = latencies.stream().sorted().toList();
        System.out.printf(java.util.Locale.ROOT,
                "{\"requests\":%d,\"concurrency\":%d,\"failures\":%d,\"perSecond\":%.0f,\"p50ms\":%.2f,\"p99ms\":%.2f}%n",
                requests, concurrency, failures.get(), requests / seconds,
                sorted.get(sorted.size() / 2) / 1e6, sorted.get((int) (sorted.size() * 0.99)) / 1e6);
    }

    static int send(String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
