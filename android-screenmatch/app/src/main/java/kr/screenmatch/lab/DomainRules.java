package kr.screenmatch.lab;

import java.net.IDN;
import java.net.URI;
import java.util.*;
import java.util.regex.*;

/** No network requests, redirects, or OCR correction; preserve uncertain evidence. */
public final class DomainRules {
    public static final Map<String, List<String>> DOMAINS = Map.of(
        "naver", List.of("naver.com"),
        "police", List.of("police.go.kr"),
        "nhis", List.of("nhis.or.kr"),
        "gov24", List.of("gov.kr"),
        "cjlogistics", List.of("cjlogistics.com")
    );
    private static final Pattern URL = Pattern.compile(
        "(?i)(?:https?://|www\\.)[^\\s<>\"'\\[\\]]+|(?<![\\p{L}\\p{N}@._-])(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,24}(?![\\p{L}\\p{N}_.@-])(?:/[^\\s<>\"'\\[\\]]*)?");
    public static String host(String input) {
        try {
            String value = input.trim().replaceAll("[.,;:!?)}]+$", "");
            URI uri = new URI(value.contains("://") ? value : "https://" + value);
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) return null;
            String authority = uri.getRawAuthority();
            if (authority == null || authority.contains("@") || authority.contains("\\")) return null;
            String name = uri.getHost();
            if (name == null) name = authority.replaceFirst(":\\d+$", "");
            name = IDN.toASCII(name, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
            if (name.endsWith(".")) name = name.substring(0, name.length() - 1);
            if (!name.contains(".") || name.contains("..")) return null;
            return name;
        } catch (Exception ignored) { return null; }
    }
    public static List<String> extractHosts(String text) {
        LinkedHashSet<String> hosts = new LinkedHashSet<>();
        Matcher matcher = URL.matcher(text);
        while (matcher.find()) {
            String candidate = host(matcher.group());
            if (candidate != null) hosts.add(candidate);
        }
        return new ArrayList<>(hosts);
    }
    public static boolean matches(String host, String registeredDomain) {
        return host.equals(registeredDomain) || host.endsWith("." + registeredDomain);
    }
    public static final class Assessment {
        public final String status, title, detail;
        public Assessment(String status, String title, String detail) {
            this.status = status; this.title = title; this.detail = detail;
        }
    }
    public static Assessment assess(String brandId, String brandName, float similarity,
                                     float threshold, List<String> hosts, String selectedHost) {
        if (!DOMAINS.containsKey(brandId) || !Float.isFinite(similarity) || similarity < threshold) {
            return new Assessment("INCONCLUSIVE", "판단 보류", "브랜드 후보를 충분히 확정하지 못했습니다. 검색 점수와 실험 임계값을 확인하세요.");
        }
        if (hosts.isEmpty()) return new Assessment("INCONCLUSIVE", "판단 보류", "OCR에서 비교할 주소를 찾지 못했습니다. 주소 표시줄이 보이는 화면으로 다시 검사하세요.");
        String candidate = selectedHost;
        if (candidate == null && hosts.size() == 1) candidate = hosts.get(0);
        if (candidate == null || !hosts.contains(candidate)) {
            return new Assessment("INCONCLUSIVE", "비교할 주소를 선택하세요", "여러 주소가 감지됐습니다. 아래 OCR 주소 중 실제 비교할 주소를 선택하면 판정합니다.");
        }
        for (String allowed : DOMAINS.get(brandId)) {
            if (matches(candidate, allowed)) return new Assessment("DOMAIN_MATCH", "등록 도메인 일치", brandName + " 후보와 " + candidate + "가 일치합니다. 도메인 일치만 확인한 결과이며 안전을 보장하지 않습니다.");
        }
        return new Assessment("SUSPICIOUS", "도메인 불일치 · 의심", brandName + " 후보의 등록 도메인(" + String.join(", ", DOMAINS.get(brandId)) + ")과 OCR 주소 " + candidate + "가 다릅니다. OCR 인식과 검색 후보가 맞는지 확인하세요.");
    }
    private DomainRules() {}
}
