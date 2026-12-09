package com.example.moogle.service;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;

// One direct HTTP hop per invocation. DNS validation and the actual connection
// use the same address. TLS still verifies the original hostname.
final class PublicPageFetcher implements WebCrawler.Fetcher {
    private static final ThreadPoolExecutor DNS = new ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                Thread thread = new Thread(task, "moogle-dns");
                thread.setDaemon(true);
                return thread;
            });
    static final int MAX_BYTES = 1024 * 1024;
    interface Resolver { InetAddress[] resolve(String host) throws UnknownHostException; }
    private final Resolver resolver;

    PublicPageFetcher() { this(InetAddress::getAllByName); }
    PublicPageFetcher(Resolver resolver) { this.resolver = resolver; }

    // Use globally routable IPv4 only. IPv6-only sites fall back until an
    // equivalent IPv6 transport policy is available.
    static boolean publicV4(InetAddress address) {
        byte[] bytes = address.getAddress();
        if (bytes.length != 4) return false;
        int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
        return a > 0 && a < 224 && a != 10 && a != 127
                && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 169 && b == 254) && !(a == 172 && b >= 16 && b <= 31)
                && !(a == 192 && (b == 168 || b == 0 || (b == 88 && c == 99)))
                && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                && !(a == 203 && b == 0 && c == 113)
                && !address.getHostAddress().equals("168.63.129.16");
    }

    @Override
    public WebCrawler.Reply get(URI uri, long deadline) throws IOException {
        String host = uri.getHost();
        // Numeric aliases, local names and IPv6 literals never enter curl's URL parser.
        boolean domain = host.matches("(?i)[a-z0-9.-]+\\.[a-z]{2,63}");
        boolean ipv4 = host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}");
        if ((!domain && !ipv4) || host.endsWith(".localhost")
                || host.endsWith(".local") || host.endsWith(".internal")) throw new IOException("Host");
        Future<InetAddress[]> lookup;
        try {
            lookup = DNS.submit(() -> resolver.resolve(host));
        } catch (RejectedExecutionException e) {
            throw new IOException("DNS busy");
        }
        InetAddress address;
        try {
            InetAddress[] addresses = lookup.get(Math.min(3000, remaining(deadline)), TimeUnit.MILLISECONDS);
            // Pin only a validated answer; curl does not resolve the name again.
            address = Arrays.stream(addresses).filter(PublicPageFetcher::publicV4)
                    .findFirst().orElseThrow(() -> new IOException("Address unavailable"));
            for (InetAddress answer : addresses) {
                if (ipv4 && !address.getHostAddress().equals(host)) throw new IOException("Address mismatch");
                if (answer instanceof Inet4Address && !publicV4(answer)) throw new IOException("Address denied");
            }
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("DNS unavailable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        } finally {
            lookup.cancel(true);
        }
        int port = uri.getPort() >= 0 ? uri.getPort() : (uri.getScheme().equals("https") ? 443 : 80);
        String time = Double.toString(Math.min(5000, remaining(deadline)) / 1000.0);
        // The response body precedes four metadata lines. Redirects are handled
        // by the crawler only after checking the destination and robots rules.
        var command = List.of("curl", "--disable", "--silent", "--globoff", "--noproxy", "*",
                "--proto", "=http,https", "--resolve", host + ":" + port + ":" + address.getHostAddress(),
                "--user-agent", "MoogleBot", "--connect-timeout", "3", "--max-time", time,
                "--max-filesize", Integer.toString(MAX_BYTES), "--write-out",
                "\n%{http_code}\n%{content_type}\n%{redirect_url}\n",
                "--url", uri.toASCIIString());
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (var stream = process.getInputStream()) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 8193);
            if (bytes.length > MAX_BYTES + 8192 || !process.waitFor(remaining(deadline), TimeUnit.MILLISECONDS)
                    || process.exitValue() != 0) throw new IOException("Fetch incomplete");
            String packet = new String(bytes, StandardCharsets.ISO_8859_1);
            int end = packet.length() - 1;
            int redirect = packet.lastIndexOf('\n', end - 1);
            int type = packet.lastIndexOf('\n', redirect - 1);
            int status = packet.lastIndexOf('\n', type - 1);
            if (status < 0 || status > MAX_BYTES || !packet.endsWith("\n")) throw new IOException("Response size");
            return new WebCrawler.Reply(Integer.parseInt(packet.substring(status + 1, type)),
                    packet.substring(type + 1, redirect), packet.substring(redirect + 1, end),
                    Arrays.copyOf(bytes, status));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        } finally {
            process.destroyForcibly();
        }
    }

    private static long remaining(long deadline) throws IOException {
        long millis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (millis <= 0 || Thread.currentThread().isInterrupted()) throw new IOException("Deadline");
        return millis;
    }
}
