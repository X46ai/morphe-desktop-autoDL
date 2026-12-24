package app.morphe.engine.downloadhelper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProviderSelectionTest {
    private static final long BUILD = 386421780L;
    private static final String RELEASE = "https://www.apkmirror.com/apk/instagram/instagram-instagram/instagram-458-0-0-58-163-release/";
    private static String variant(int number) {
        return RELEASE + "instagram-458-0-0-58-163-" + number + "-android-apk-download/";
    }

    private static String row(int number, long code, String dpi) {
        return """
            <div data-index="%d" class='variant table-row selected'>
              <a href='%s'>458.0.0.58.163</a><span class="apkm-badge">BUNDLE</span>
              <span class='colorLightBlack small'>%d</span>
              <div>arm64-v8a</div><div>Android 9.0+</div><div>%s</div>
            </div>
            """.formatted(number, variant(number), code, dpi);
    }

    @Test void bothMatchingBundlesSurviveEarlierWrongVariants() throws Exception {
        var requests = new ArrayList<String>();
        var candidates = HelperFacade.apkMirror("com.instagram.android", "Instagram", "458.0.0.58.163",
                new long[]{BUILD}, 35, new HelperFacade.Fetcher() {
                    public String get(String url, String referer) {
                        requests.add(url);
                        return row(1, 386513158, "nodpi") + row(7, BUILD, "320-480dpi")
                                + row(8, BUILD, "480-640dpi");
                    }
                    public File download(String url, String referer, String pkg, String version, String type) {
                        throw new AssertionError("Only inspect the listing");
                    }
                }, variant(1));
        assertEquals(List.of(RELEASE), requests);
        assertEquals(List.of(variant(7), variant(8)), candidates.stream().map(c -> c.url).toList());
        assertTrue(candidates.stream().allMatch(c -> c.buildCode == BUILD &&
                c.type.equals("apkm") && c.architecture.equals("arm64-v8a")));
    }

    @Test void uptodownChecksAllUnknownRowsAfterExactBuilds() {
        var rows = new ArrayList<JSONObject>();
        for (int i = 1; i <= 48; i++) rows.add(new JSONObject().put("fileID", i).put("kindFile", "apk"));
        long[] wanted = {BUILD};
        assertEquals(rows, UptodownApi.selectFiles(rows, wanted));
        rows.get(2).put("kindFile", "xapk");
        assertEquals(List.of(rows.get(0), rows.get(2)), UptodownApi.selectFiles(rows, new long[0]));
        rows.get(47).put("version_code", BUILD);
        assertEquals(rows.get(47), UptodownApi.selectFiles(rows, wanted).get(0));
        assertEquals(48, UptodownApi.selectFiles(rows, wanted).size());
    }

    @Test void uptodownRejectsKnownWrongBuilds() {
        var wrong = new JSONObject().put("fileID", 1).put("versionCode", 386513158);
        assertTrue(UptodownApi.selectFiles(List.of(wrong), new long[]{BUILD}).isEmpty());
    }
}
