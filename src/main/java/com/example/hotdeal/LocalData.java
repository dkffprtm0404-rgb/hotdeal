package com.example.hotdeal;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class LocalData {

    private final Path directory;
    private final JsonMapper mapper;

    LocalData(@Value("${hotdeal.data-dir:.data}") String directory, JsonMapper mapper) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
        this.mapper = mapper;
    }

    <T> T read(String name, Class<T> type) throws IOException {
        try (var input = Files.newInputStream(directory.resolve(name))) {
            return mapper.readValue(input, type);
        } catch (NoSuchFileException ignored) {
            return null;
        } catch (JacksonException error) {
            throw new IOException("로컬 JSON 파일을 읽을 수 없습니다.", error);
        }
    }

    void write(String name, Object value) throws IOException {
        Files.createDirectories(directory);
        var target = directory.resolve(name);
        var temporary = Files.createTempFile(directory, name, ".tmp");
        try {
            Files.write(temporary, mapper.writeValueAsBytes(value));
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (JacksonException error) {
            throw new IOException("로컬 JSON 파일을 저장할 수 없습니다.", error);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
