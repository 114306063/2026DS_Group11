package com.example.moogle.service;

import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;

import static com.example.moogle.service.CrawlFailure.Reason.*;

// One direct HTTP hop per invocation. DNS validation and the actual connection
// use the same address. TLS still verifies the original hostname.
final class PublicPageFetcher implements WebCrawler.Fetcher {

    private static final ThreadPoolExecutor DNS =
            new ThreadPoolExecutor(
                    0, 8, 30, TimeUnit.SECONDS,
                    new SynchronousQueue<>(),
                    task -> {
                        Thread thread = new Thread(task, "moogle-dns");
                        thread.setDaemon(true);
                        return thread;
                    });

    private static final ThreadPoolExecutor OUTPUT_READERS =
            new ThreadPoolExecutor(8, 8, 30, TimeUnit.SECONDS,
                    new SynchronousQueue<>(), task -> {
                        Thread thread = new Thread(task, "moogle-curl-reader");
                        thread.setDaemon(true);
                        return thread;
                    }, new ThreadPoolExecutor.AbortPolicy());

    static final int MAX_BYTES = 1024 * 1024;

    interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final Resolver resolver;

    PublicPageFetcher() {
        this(InetAddress::getAllByName);
    }

    PublicPageFetcher(Resolver resolver) {
        this.resolver = resolver;
    }

    // Preserve the existing globally routable IPv4 policy.
    static boolean publicV4(InetAddress address) {
        byte[] bytes = address.getAddress();

        if (bytes.length != 4) return false;

        int a = bytes[0] & 255;
        int b = bytes[1] & 255;
        int c = bytes[2] & 255;

        return a > 0 && a < 224 && a != 10 && a != 127
                && !(a == 100 && b >= 64 && b <= 127)
                && !(a == 169 && b == 254)
                && !(a == 172 && b >= 16 && b <= 31)
                && !(a == 192 && (b == 168 || b == 0
                        || (b == 88 && c == 99)))
                && !(a == 198 && (b == 18 || b == 19
                        || (b == 51 && c == 100)))
                && !(a == 203 && b == 0 && c == 113)
                && !address.getHostAddress().equals("168.63.129.16");
    }

    @Override
    public WebCrawler.Reply get(URI uri, long deadline)
            throws IOException {

        remaining(deadline);

        String host = uri.getHost();

        if (host == null) {
            throw new CrawlFailure(POLICY_BLOCKED);
        }

        boolean domain =
                host.matches("(?i)[a-z0-9.-]+\\.[a-z]{2,63}");

        boolean ipv4 =
                host.matches(
                        "(?:0|[1-9][0-9]{0,2})"
                        + "(?:\\.(?:0|[1-9][0-9]{0,2})){3}");

        if ((!domain && !ipv4)
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")) {
            throw new CrawlFailure(POLICY_BLOCKED);
        }

        Future<InetAddress[]> lookup;

        try {
            lookup = DNS.submit(() -> resolver.resolve(host));
        } catch (RejectedExecutionException e) {
            throw new CrawlFailure(DNS_FAILED);
        }

        InetAddress address;

        try {
            InetAddress[] addresses = lookup.get(
                    Math.min(3000, remaining(deadline)),
                    TimeUnit.MILLISECONDS);

            // Preserve the existing public-address validation.
            for (InetAddress answer : addresses) {
                if (answer instanceof Inet4Address
                        && !publicV4(answer)) {
                    throw new CrawlFailure(POLICY_BLOCKED);
                }
            }

            address = Arrays.stream(addresses)
                    .filter(PublicPageFetcher::publicV4)
                    .findFirst()
                    .orElseThrow(() ->
                            new CrawlFailure(DNS_FAILED));

            if (ipv4 && !address.getHostAddress().equals(host)) {
                throw new CrawlFailure(POLICY_BLOCKED);
            }

        } catch (ExecutionException e) {
            throw new CrawlFailure(DNS_FAILED);

        } catch (TimeoutException e) {
            throw timeoutFailure(deadline);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CrawlFailure(FETCH_FAILED);

        } finally {
            lookup.cancel(true);
        }

        int port = uri.getPort() >= 0
                ? uri.getPort()
                : (uri.getScheme().equals("https") ? 443 : 80);

        String time = Double.toString(
                Math.min(5000, remaining(deadline)) / 1000.0);

        // Preserve the existing DNS pinning, TLS validation,
        // proxy restrictions and transport limits.
        var command = List.of(
                "curl",
                "--disable",
                "--silent",
                "--compressed",
                "--globoff",
                "--noproxy", "*",
                "--proto", "=http,https",
                "--resolve",
                host + ":" + port + ":" + address.getHostAddress(),
                "--user-agent", "MoogleBot",
                "--connect-timeout", "3",
                "--max-time", time,
                "--max-filesize", Integer.toString(MAX_BYTES),
                "--write-out",
                "\n%{http_code}\n%{content_type}\n%{redirect_url}\n",
                "--url", uri.toASCIIString());

        Process process;

        try {
            process = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (IOException e) {
            throw new CrawlFailure(FETCH_FAILED);
        }

        try {

            byte[] bytes = readProcessOutput(process, deadline);

            if (bytes.length > MAX_BYTES + 8192) {
                throw new CrawlFailure(RESPONSE_TOO_LARGE);
            }

            if (!process.waitFor(
                    remaining(deadline), TimeUnit.MILLISECONDS)) {
                throw timeoutFailure(deadline);
            }

            int exitCode = process.exitValue();

            if (exitCode != 0) {
                throw classifyExitCode(exitCode, deadline);
            }

            remaining(deadline);

            return parseReply(bytes);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CrawlFailure(FETCH_FAILED);

        } catch (CrawlFailure e) {
            throw e;

        } catch (IOException e) {
            throw new CrawlFailure(FETCH_FAILED);

        } finally {
            process.destroyForcibly();
        }
    }

    // curl decompresses stdout. Enforce the body limit again after excluding its metadata.
    static WebCrawler.Reply parseReply(byte[] bytes) throws CrawlFailure {
        String packet = new String(
                bytes, StandardCharsets.ISO_8859_1);

        int end = packet.length() - 1;
        int redirect = packet.lastIndexOf('\n', end - 1);
        int type = packet.lastIndexOf('\n', redirect - 1);
        int status = packet.lastIndexOf('\n', type - 1);

        if (status < 0 || !packet.endsWith("\n")) {
            throw new CrawlFailure(FETCH_FAILED);
        }

        if (status > MAX_BYTES) {
            throw new CrawlFailure(RESPONSE_TOO_LARGE);
        }

        int httpStatus;

        try {
            httpStatus = Integer.parseInt(
                    packet.substring(status + 1, type));
        } catch (NumberFormatException e) {
            throw new CrawlFailure(FETCH_FAILED);
        }

        return new WebCrawler.Reply(
                httpStatus,
                packet.substring(type + 1, redirect),
                packet.substring(redirect + 1, end),
                Arrays.copyOf(bytes, status));
    }

    private static byte[] readProcessOutput(Process process, long deadline)
            throws IOException {
        Future<byte[]> reader;
        try {
            reader = OUTPUT_READERS.submit(() -> {
                try (var stream = process.getInputStream()) {
                    return stream.readNBytes(MAX_BYTES + 8193);
                }
            });
        } catch (RejectedExecutionException e) {
            process.destroyForcibly();
            throw new CrawlFailure(CAPACITY_REJECTED);
        }
        try {
            return reader.get(remaining(deadline), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw timeoutFailure(deadline);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CrawlFailure(System.nanoTime() - deadline >= 0
                    ? DEADLINE_EXCEEDED : FETCH_FAILED);
        } catch (ExecutionException e) {
            throw new CrawlFailure(FETCH_FAILED);
        } finally {
            if (!reader.isDone()) {
                process.destroyForcibly();
                reader.cancel(true);
            }
        }
    }

    // Classify curl failures without storing raw stderr or URLs.
    static CrawlFailure classifyExitCode(
            int exitCode, long deadline) {

        return switch (exitCode) {
            case 6 -> new CrawlFailure(DNS_FAILED);
            case 28 -> timeoutFailure(deadline);
            case 63 -> new CrawlFailure(RESPONSE_TOO_LARGE);
            default -> new CrawlFailure(FETCH_FAILED);
        };
    }

    private static CrawlFailure timeoutFailure(long deadline) {

        if (System.nanoTime() - deadline >= 0) {
            return new CrawlFailure(DEADLINE_EXCEEDED);
        }

        return new CrawlFailure(TIMEOUT);
    }

    private static long remaining(long deadline)
            throws IOException {

        long millis = TimeUnit.NANOSECONDS.toMillis(
                deadline - System.nanoTime());

        if (millis <= 0) {
            throw new CrawlFailure(DEADLINE_EXCEEDED);
        }

        if (Thread.currentThread().isInterrupted()) {
            throw new CrawlFailure(FETCH_FAILED);
        }

        return millis;
    }
}
