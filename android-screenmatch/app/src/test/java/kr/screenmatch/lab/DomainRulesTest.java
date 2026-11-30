package kr.screenmatch.lab;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class DomainRulesTest {
    private String assess(float score, List<String> hosts, String selected) {
        return DomainRules.assess("naver", "네이버", score, .90f, hosts, selected).status;
    }
    @Test public void rootAndSubdomainsMatchOnlyAtLabelBoundary() {
        assertTrue(DomainRules.matches("naver.com", "naver.com"));
        assertTrue(DomainRules.matches("nid.naver.com", "naver.com"));
        assertFalse(DomainRules.matches("evilnaver.com", "naver.com"));
        assertFalse(DomainRules.matches("naver.com.example.net", "naver.com"));
        assertFalse(DomainRules.matches("naver-com.example", "naver.com"));
    }
    @Test public void extractsAndNormalizesVisibleUrlsWithoutFetching() {
        assertEquals(List.of("nid.naver.com", "gov.kr", "www.nhis.or.kr"),
            DomainRules.extractHosts("HTTPS://NID.NAVER.COM/login?x=1\ngov.kr\nwww.nhis.or.kr\ngov.kr"));
        assertEquals("gov.kr", DomainRules.host("https://gov.kr:443/path"));
        assertEquals("gov.kr", DomainRules.host("https://gov.kr/)."));
    }
    @Test public void doesNotInterpretEmailOrPartialHostAsWebsite() {
        assertTrue(DomainRules.extractHosts("help@nid.naver.com naver.com123 naver.com_foo").isEmpty());
    }
    @Test public void rejectsMisleadingOrUnsupportedAuthority() {
        assertNull(DomainRules.host("https://naver.com@evil.example/path"));
        assertNull(DomainRules.host("javascript://naver.com"));
        assertNull(DomainRules.host("https://naver.com\\evil.example"));
        assertNull(DomainRules.host("https://localhost"));
        assertEquals("xn--bcher-kva.example", DomainRules.host("https://bücher.example"));
    }
    @Test public void thresholdAndMissingEvidenceDefer() {
        assertEquals("INCONCLUSIVE", assess(.899f, List.of("evil.example"), null));
        assertEquals("INCONCLUSIVE", assess(Float.NaN, List.of("evil.example"), null));
        assertEquals("INCONCLUSIVE", assess(.99f, List.of(), null));
        assertEquals("INCONCLUSIVE", DomainRules.assess("other", "기타", 1f, .9f, List.of("evil.example"), null).status);
    }
    @Test public void mismatchIsSuspiciousAndMatchDoesNotClaimSafety() {
        assertEquals("SUSPICIOUS", assess(.90f, List.of("naver.com.evil.example"), null));
        assertEquals("DOMAIN_MATCH", assess(.99f, List.of("nid.naver.com"), null));
    }
    @Test public void ambiguousHostsRequireSelectionFromDetectedEvidence() {
        List<String> hosts = List.of("naver.com", "evil.example");
        assertEquals("INCONCLUSIVE", assess(.99f, hosts, null));
        assertEquals("INCONCLUSIVE", assess(.99f, hosts, "unknown.example"));
        assertEquals("DOMAIN_MATCH", assess(.99f, hosts, "naver.com"));
        assertEquals("SUSPICIOUS", assess(.99f, hosts, "evil.example"));
    }
}
