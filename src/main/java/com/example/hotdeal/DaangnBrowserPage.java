package com.example.hotdeal;

import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

final class DaangnBrowserPage implements DaangnUsedListings.Reader {
    private static final long MAX_HTML_BYTES = 3 * 1024 * 1024;
    private static final int TIMEOUT_SECONDS = 25;
    private final Path browser;

    private DaangnBrowserPage(Path browser) {
        this.browser = browser;
    }

    static DaangnUsedListings.Reader localReader() {
        for (var candidate : installedBrowsers()) {
            if (Files.isRegularFile(candidate)) return new DaangnBrowserPage(candidate);
        }
        return (url, cookies) -> PublicPage.read(url, 2 * 1024 * 1024, "text/html", 10_000, cookies);
    }

    private static List<Path> installedBrowsers() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) return List.of();
        var roots = new ArrayList<Path>();
        for (var variable : List.of("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA")) {
            var root = System.getenv(variable);
            if (root != null && !root.isBlank()) roots.add(Path.of(root));
        }
        var browsers = new ArrayList<Path>();
        for (var root : roots) browsers.add(root.resolve("Google/Chrome/Application/chrome.exe"));
        for (var root : roots) browsers.add(root.resolve("Microsoft/Edge/Application/msedge.exe"));
        return browsers;
    }

    @Override
    public PublicPage.Response read(URI url, CookieManager cookies) throws IOException {
        var work = Files.createTempDirectory("hotdeal-daangn-");
        var output = work.resolve("page.html");
        try {
            var process = new ProcessBuilder(browser.toString(), "--headless=new", "--no-first-run", "--no-default-browser-check",
                    "--disable-background-networking", "--lang=ko-KR", "--user-data-dir=" + work.resolve("profile"),
                    "--dump-dom", url.toASCIIString())
                    .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    throw new IOException("당근 검색 페이지를 열지 못했습니다.");
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IOException("당근 검색이 중단됐습니다.", error);
            } finally {
                if (process.isAlive()) {
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                }
            }
            if (Files.size(output) > MAX_HTML_BYTES) throw new IOException("당근 검색 페이지가 읽기 한도를 넘었습니다.");
            var html = Files.readString(output);
            if (!html.contains("window.__remixContext") && (html.contains("The request could not be satisfied")
                    || html.contains("HTTP ERROR 403") || html.contains("HTTP ERROR 429"))) {
                return new PublicPage.Response(403, "", null, null);
            }
            return new PublicPage.Response(200, html, null, null);
        } finally {
            deleteTemporaryProfile(work);
        }
    }

    private static void deleteTemporaryProfile(Path work) {
        try (var entries = Files.walk(work)) {
            for (var entry : entries.sorted(Comparator.reverseOrder()).toList()) {
                try {
                    Files.deleteIfExists(entry);
                } catch (IOException ignored) {
                    // Chromium can release profile files asynchronously on Windows.
                }
            }
        } catch (IOException ignored) {
            // Cleanup must not discard a successful search.
        }
    }
}
