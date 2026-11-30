package kr.screenmatch.lab;

import android.content.res.AssetManager;
import android.net.Uri;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Offline lookalike fixtures. Every request to these exact hosts stays inside the APK. */
final class MockSites {
    static final class Site {
        final String brandId, label, host, asset;
        Site(String brandId, String label, String host, String asset) {
            this.brandId = brandId; this.label = label; this.host = host; this.asset = asset;
        }
        String url() { return "https://" + host + "/"; }
    }
    static final List<Site> ALL = List.of(
        new Site("naver", "네이버", "naver-demo.test", "naver.png"),
        new Site("gov24", "정부24", "gov24-demo.test", "gov24.jpg"),
        new Site("nhis", "건강보험", "nhis-demo.test", "nhis.png"),
        new Site("police", "경찰청", "police-demo.test", "police.png"),
        new Site("cjlogistics", "CJ택배", "cj-demo.test", "cjlogistics.png")
    );
    static WebResourceResponse intercept(AssetManager assets, Uri uri, String method) {
        Site site = ALL.stream().filter(s -> s.host.equalsIgnoreCase(uri.getHost())).findFirst().orElse(null);
        if (site == null) return null;
        // Never fall through to DNS/network, even for missing resources or unsupported methods.
        if (!"GET".equals(method)) return response("text/plain", 405, "Method Not Allowed", bytes("Read-only test page"));
        String path = uri.getPath();
        if ("/".equals(path) || path == null || path.isEmpty()) {
            String html = "<!doctype html><html lang='ko'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>" + site.label + " 모의 피싱 테스트</title>"
                + "<style>html,body{margin:0;width:100%;height:100%;overflow:hidden;background:white}"
                + "img{display:block;width:100%;height:100%;object-fit:fill;pointer-events:none;user-select:none}</style>"
                + "</head><body><img src='/screen' alt='" + site.label
                + " 화면을 재현한 로컬 테스트 이미지. 입력이나 전송 기능이 없습니다.'></body></html>";
            return response("text/html", 200, "OK", bytes(html));
        }
        if ("/screen".equals(path)) {
            try {
                return response(site.asset.endsWith(".jpg") ? "image/jpeg" : "image/png", 200, "OK", assets.open("mock_sites/" + site.asset));
            } catch (IOException error) {
                return response("text/plain", 500, "Internal Server Error", bytes("Missing local test image"));
            }
        }
        return response("text/plain", 404, "Not Found", bytes("Local test resource not found"));
    }
    private static ByteArrayInputStream bytes(String value) { return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8)); }
    private static WebResourceResponse response(String mime, int code, String reason, InputStream body) {
        return new WebResourceResponse(mime, mime.startsWith("text/") ? "UTF-8" : null, code, reason,
            Map.of("Cache-Control", "no-store", "X-Content-Type-Options", "nosniff",
                "Content-Security-Policy", "default-src 'none'; img-src 'self'; style-src 'unsafe-inline'; connect-src 'none'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'"), body);
    }
    private MockSites() {}
}
