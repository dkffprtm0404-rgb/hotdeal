package com.example.hotdeal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
        var connection = (HttpURLConnection) address.toURL().openConnection();
        connection.setConnectTimeout(2_000);
        connection.setReadTimeout(3_000);
        connection.setInstanceFollowRedirects(false);
        connection.setRequestProperty("User-Agent", "HotdealRadar/1.1 (local deal reader)");
        connection.setRequestProperty("Accept", accept);
        if (authorization != null) connection.setRequestProperty("Authorization", authorization);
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
