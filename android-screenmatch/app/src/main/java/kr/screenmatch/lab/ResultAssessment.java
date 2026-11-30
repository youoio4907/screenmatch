package kr.screenmatch.lab;

/** One verdict implementation for the result screen and the notification. */
public final class ResultAssessment {
    public static DomainRules.Assessment assess(ScanState.Snapshot result, float threshold, String selectedHost) {
        if (result == null || result.ocr == null) {
            return new DomainRules.Assessment("INCONCLUSIVE", "판단 보류",
                result != null && !result.error.isEmpty() ? result.error : "OCR 결과가 없어 주소를 비교하지 못했습니다.");
        }
        VisualSearch.Match best = result.matches.isEmpty() ? null : result.matches.get(0);
        boolean tiedBrands = best != null && result.matches.stream().anyMatch(
            m -> !m.brandId.equals(best.brandId) && Math.abs(m.similarity - best.similarity) < 1e-7);
        return DomainRules.assess(best == null || tiedBrands ? "" : best.brandId,
            best == null ? "" : best.brandName, best == null ? Float.NaN : best.similarity,
            result.config==null?threshold:result.config.threshold, result.ocr.hosts, selectedHost);
    }
    public static String notificationTitle(DomainRules.Assessment assessment) {
        return switch (assessment.status) {
            case "SUSPICIOUS" -> "의심 · 등록 도메인 불일치";
            case "DOMAIN_MATCH" -> "등록 도메인 일치";
            default -> "판단 보류";
        };
    }
    public static String notificationText(ScanState.Snapshot result, DomainRules.Assessment assessment) {
        if ("SUSPICIOUS".equals(assessment.status)) return "브랜드 후보와 화면 주소가 다릅니다. 눌러서 확인하세요.";
        if ("DOMAIN_MATCH".equals(assessment.status)) return "등록 도메인이 일치합니다. 안전을 보장하는 판정은 아닙니다.";
        if (result.ocr == null) return "글자·주소 인식을 완료하지 못했습니다. 눌러서 확인하세요.";
        if (result.ocr.hosts.size() > 1) return "여러 주소가 읽혔습니다. 눌러서 비교할 주소를 선택하세요.";
        return "브랜드 또는 주소 근거가 부족합니다. 눌러서 확인하세요.";
    }
    private ResultAssessment() {}
}
