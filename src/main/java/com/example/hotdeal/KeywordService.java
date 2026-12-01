package com.example.hotdeal;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

@Service
class KeywordService {

    private static final int MAX_RULES = 12;
    private static final String FILE = "keywords.json";

    record Rule(String label, long addedAt) {}
    record Settings(long revision, List<Rule> rules) {}
    record Change(String action, String label, List<Rule> rules) {}
    record Saved(int format, long revision, List<Rule> rules) {}

    static class InvalidChange extends IllegalArgumentException {
        InvalidChange(String message) { super(message); }
    }

    private final LocalData data;
    private final Clock clock;
    private Settings settings = new Settings(0, List.of());
    private boolean readFailure;

    KeywordService(LocalData data, Clock clock) {
        this.data = data;
        this.clock = clock;
        try {
            var saved = data.read(FILE, Saved.class);
            if (saved != null) {
                if (saved.format() != 1 || saved.revision() < 0 || saved.rules() == null) {
                    throw new IOException("지원하지 않는 키워드 파일 형식입니다.");
                }
                settings = new Settings(saved.revision(), cleanRules(saved.rules()));
            }
        } catch (IOException error) {
            readFailure = true;
        }
    }

    synchronized Settings view() {
        return settings;
    }

    synchronized Settings change(Change change) throws IOException {
        if (readFailure) throw new IOException("저장된 키워드 설정을 읽을 수 없습니다.");
        if (change == null || change.action() == null) throw new InvalidChange("키워드 설정 형식을 확인해 주세요.");
        var rules = new ArrayList<>(settings.rules());
        switch (change.action()) {
            case "add" -> {
                var label = requireLabel(change.label());
                var key = DealGroups.fold(label);
                if (rules.stream().anyMatch(rule -> DealGroups.fold(rule.label()).equals(key))) {
                    throw new InvalidChange("이미 등록된 키워드입니다.");
                }
                rules.add(new Rule(label, clock.millis()));
            }
            case "remove" -> {
                var key = DealGroups.fold(requireLabel(change.label()));
                rules.removeIf(rule -> DealGroups.fold(rule.label()).equals(key));
            }
            case "import" -> {
                if (change.rules() == null || change.rules().size() > MAX_RULES) {
                    throw new InvalidChange("키워드 설정 형식을 확인해 주세요.");
                }
                var known = rules.stream().map(rule -> DealGroups.fold(rule.label()))
                        .collect(Collectors.toSet());
                for (var rule : cleanRules(change.rules())) {
                    if (known.add(DealGroups.fold(rule.label()))) rules.add(rule);
                }
            }
            default -> throw new InvalidChange("키워드 설정 형식을 확인해 주세요.");
        }
        if (rules.size() > MAX_RULES) throw new InvalidChange("키워드는 최대 12개까지 등록할 수 있습니다.");
        if (rules.equals(settings.rules())) return settings;
        var next = new Settings(settings.revision() + 1, List.copyOf(rules));
        data.write(FILE, new Saved(1, next.revision(), next.rules()));
        settings = next;
        return settings;
    }

    private List<Rule> cleanRules(List<Rule> rules) {
        var unique = new LinkedHashMap<String, Rule>();
        for (var rule : rules) {
            var label = rule == null ? "" : label(rule.label());
            if (label.isEmpty()) continue;
            long addedAt = rule.addedAt() < 0 ? clock.millis() : Math.min(rule.addedAt(), clock.millis());
            unique.putIfAbsent(DealGroups.fold(label), new Rule(label, addedAt));
        }
        return unique.values().stream().limit(MAX_RULES).toList();
    }

    private static String label(String value) {
        var trimmed = value == null ? "" : value.strip();
        if (trimmed.length() > 32 || trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0
                || DealGroups.fold(trimmed).isEmpty()) return "";
        return trimmed;
    }

    private static String requireLabel(String value) {
        var label = label(value);
        if (label.isEmpty()) throw new InvalidChange("키워드를 1~32자 사이로 입력해 주세요.");
        return label;
    }
}
