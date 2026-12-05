import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

public class Main {
    private static final double[] BOUNDS = {0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10};
    private static final String[] LE = {"0.005", "0.01", "0.025", "0.05", "0.1", "0.25", "0.5", "1", "2.5", "5", "10"};

    // counter: http_requests_total{code,method,route}
    private static final Map<String, LongAdder> REQUESTS = new ConcurrentHashMap<>();
    // histogram: http_request_duration_seconds{method,route}
    private static final Map<String, Hist> DURATIONS = new ConcurrentHashMap<>();

    private static class Hist {
        final long[] counts = new long[BOUNDS.length];
        long count;
        double sum;

        synchronized void observe(double v) {
            for (int i = 0; i < BOUNDS.length; i++) {
                if (v <= BOUNDS[i]) { counts[i]++; break; }
            }
            count++;
            sum += v;
        }

        synchronized void write(StringBuilder sb, String labels) {
            long cum = 0;
            for (int i = 0; i < BOUNDS.length; i++) {
                cum += counts[i];
                sb.append("http_request_duration_seconds_bucket{").append(labels)
                  .append(",le=\"").append(LE[i]).append("\"} ").append(cum).append('\n');
            }
            sb.append("http_request_duration_seconds_bucket{").append(labels)
              .append(",le=\"+Inf\"} ").append(count).append('\n');
            sb.append("http_request_duration_seconds_sum{").append(labels).append("} ").append(sum).append('\n');
            sb.append("http_request_duration_seconds_count{").append(labels).append("} ").append(count).append('\n');
        }
    }

    // BLANK 3: the route template, NOT the raw URL
    private static String routeOf(String path) {
        switch (path) {
            case "/healthz": return "/healthz";
            case "/notes":   return "/notes";
            case "/metrics": return "/metrics";
            case "/":        return "/";
            default:         return "unmatched";
        }
    }

    private static HttpHandler instrument(HttpHandler h) {
        return ex -> {
            long start = System.nanoTime();
            try {
                h.handle(ex);
            } finally {
                double secs = (System.nanoTime() - start) / 1e9;
                String method = ex.getRequestMethod();
                String route = routeOf(ex.getRequestURI().getPath());
                int code = ex.getResponseCode();
                if (code < 0) code = 500;
                REQUESTS.computeIfAbsent("code=\"" + code + "\",method=\"" + method + "\",route=\"" + route + "\"",
                        k -> new LongAdder()).increment();
                DURATIONS.computeIfAbsent("method=\"" + method + "\",route=\"" + route + "\"",
                        k -> new Hist()).observe(secs);
                System.out.println("{\"method\":\"" + method + "\",\"route\":\"" + route
                        + "\",\"status\":" + code + ",\"duration_s\":" + secs + "}");
            }
        };
    }

    private static String render() {
        StringBuilder sb = new StringBuilder();
        sb.append("# HELP http_requests_total Total HTTP requests.\n");
        sb.append("# TYPE http_requests_total counter\n");
        new TreeMap<>(REQUESTS).forEach((labels, n) ->
                sb.append("http_requests_total{").append(labels).append("} ").append(n.sum()).append('\n'));
        sb.append("# HELP http_request_duration_seconds HTTP request duration in seconds.\n");
        sb.append("# TYPE http_request_duration_seconds histogram\n");
        new TreeMap<>(DURATIONS).forEach((labels, h) -> h.write(sb, labels));
        return sb.toString();
    }

    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        String greeting = System.getenv().getOrDefault("GREETING", "Hello from INF 345!");
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);

        server.createContext("/healthz", instrument(ex -> respond(ex, 200, "ok\n")));
        server.createContext("/notes", instrument(ex -> respond(ex, 200,
            "[{\"id\":1,\"text\":\"buy milk\"},"
          + "{\"id\":2,\"text\":\"finish INF 345 week 3\"}]\n")));
        server.createContext("/metrics", instrument(ex -> respond(ex, 200, render(),
            "text/plain; version=0.0.4; charset=utf-8")));
        server.createContext("/", instrument(ex -> respond(ex, 200, greeting + "\n")));

        server.start();
        System.out.println("Listening on port " + port);
    }

    private static void respond(HttpExchange ex, int code, String body) throws IOException {
        respond(ex, code, body, "text/plain; charset=utf-8");
    }

    private static void respond(HttpExchange ex, int code, String body, String contentType) throws IOException {
        byte[] bytes = body.getBytes("UTF-8");
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(code, bytes.length);
        OutputStream out = ex.getResponseBody();
        out.write(bytes);
        out.close();
        ex.close();
    }
}