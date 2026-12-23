package com.example.hotdeal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

final class PublicPage {

    private PublicPage() {}

    record Response(int status, String body, String location, String retryAfter) {}

    static Response read(URI address, int maxBytes, String accept) throws IOException {
        return read(address, maxBytes, accept, null);
    }

    static Response read(URI address, int maxBytes, String accept, String authorization) throws IOException {
        return request(address, maxBytes, accept, authorization, null, null, 3_000);
    }

    static Response read(URI address, int maxBytes, String accept, int readTimeoutMillis, CookieManager cookies) throws IOException {
        return request(address, maxBytes, accept, null, null, null, readTimeoutMillis, cookies);
    }

    static Response post(URI address, int maxBytes, String contentType, String authorization, String body) throws IOException {
        return post(address, maxBytes, contentType, authorization, body, 3_000);
    }

    static Response post(URI address, int maxBytes, String contentType, String authorization, String body,
                         int readTimeoutMillis) throws IOException {
        return request(address, maxBytes, "application/json", authorization, contentType, body, readTimeoutMillis);
    }

    private static Response request(URI address, int maxBytes, String accept, String authorization,
                                    String contentType, String body, int readTimeoutMillis) throws IOException {
        return request(address, maxBytes, accept, authorization, contentType, body, readTimeoutMillis, null);
    }

    private static Response request(URI address, int maxBytes, String accept, String authorization,
                                    String contentType, String body, int readTimeoutMillis, CookieManager cookies) throws IOException {
        var connection = (HttpURLConnection) address.toURL().openConnection();
        connection.setConnectTimeout(2_000);
        connection.setReadTimeout(readTimeoutMillis);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "HotdealRadar/1.1 (local deal reader)");
        connection.setRequestProperty("Accept", accept);
        if (authorization != null) connection.setRequestProperty("Authorization", authorization);
        try {
            if (cookies != null) cookies.get(address, Map.of()).forEach((key, values) ->
                    connection.setRequestProperty(key, String.join("; ", values)));
            if (body != null) {
                var bytes = body.getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", contentType);
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (var output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            int status = connection.getResponseCode();
            if (cookies != null) cookies.put(address, connection.getHeaderFields());
            if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_CREATED) {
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

    static NodeList rssItems(byte[] bytes) throws IOException {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            var rss = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
            var channels = rss.getElementsByTagName("channel");
            if ("rss".equals(rss.getTagName()) && channels.getLength() == 1) {
                return ((Element) channels.item(0)).getElementsByTagName("item");
            }
        } catch (SAXException | ParserConfigurationException error) {
            throw new IOException("RSS 형식을 읽을 수 없습니다.", error);
        }
        throw new IOException("RSS 형식을 읽을 수 없습니다.");
    }

    static String rssText(Element root, String tag) {
        var node = root.getElementsByTagName(tag).item(0);
        return node == null ? "" : node.getTextContent().replaceAll("(?U)\\s+", " ").strip();
    }
}
