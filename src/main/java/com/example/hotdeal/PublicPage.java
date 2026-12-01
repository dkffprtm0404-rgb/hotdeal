package com.example.hotdeal;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;

final class PublicPage {

    private PublicPage() {}

    record Response(int status, String body, String location, String retryAfter) {}

    static Response read(URI address, int maxBytes, String accept) throws IOException {
        var connection = (HttpURLConnection) address.toURL().openConnection();
        connection.setConnectTimeout(2_000);
        connection.setReadTimeout(3_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "HotdealRadar/1.1 (local deal reader)");
        connection.setRequestProperty("Accept", accept);
        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                return new Response(status, "", connection.getHeaderField("Location"), connection.getHeaderField("Retry-After"));
            }
            try (var input = connection.getInputStream()) {
                var bytes = input.readNBytes(maxBytes + 1);
                if (bytes.length > maxBytes) throw new IOException("공개 페이지가 읽기 한도를 넘었습니다.");
                return new Response(status, new String(bytes, StandardCharsets.UTF_8), null, null);
            }
        } finally {
            connection.disconnect();
        }
    }
}
