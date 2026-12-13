// MIT licensed upstream source: https://github.com/GeneralZyonix/morphe-download-helper/blob/main/app/src/main/java/be/alterra/morphehelper/ReleaseRepo.java
// Adapted for JVM/Desktop (package, Android utility adapters).
package app.morphe.engine.downloadhelper;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * A repository that publishes release assets: GitHub, GitLab, or a Gitea/Forgejo
 * instance such as Codeberg. GitHub repositories keep the historical
 * {@code owner/repo} form; other providers are stored as their canonical URL so
 * an existing {@link GitHubAppStore} entry can carry any of them.
 */
final class ReleaseRepo {

    enum Kind {
        GITHUB,
        GITLAB,
        GITEA
    }

    final Kind kind;
    final String baseUrl;
    final String path;
    final String canonical;

    private ReleaseRepo(Kind kind, String baseUrl, String path) {
        this.kind = kind;
        this.baseUrl = baseUrl;
        this.path = path;
        this.canonical = kind == Kind.GITHUB ? path : baseUrl + "/" + path;
    }

    static ReleaseRepo parse(String value) {
        if (value == null) {
            return null;
        }
        String raw = value.trim();
        if (raw.isEmpty()) {
            return null;
        }
        int query = raw.indexOf('?');
        if (query >= 0) {
            raw = raw.substring(0, query);
        }
        int hash = raw.indexOf('#');
        if (hash >= 0) {
            raw = raw.substring(0, hash);
        }
        if (raw.endsWith("/")) {
            raw = raw.substring(0, raw.length() - 1);
        }

        String host;
        String path;
        int port = -1;
        if (raw.contains("://")) {
            try {
                URI uri = new URI(raw);
                host = uri.getHost();
                path = uri.getPath();
                port = uri.getPort();
            } catch (URISyntaxException error) {
                return null;
            }
        } else if (looksLikeHost(raw)) {
            try {
                URI uri = new URI("https://" + raw);
                host = uri.getHost();
                path = uri.getPath();
                port = uri.getPort();
            } catch (URISyntaxException error) {
                return null;
            }
        } else {
            // Historical GitHub shorthand: owner/repo
            return github(raw);
        }
        if (host == null || path == null) {
            return null;
        }
        host = host.toLowerCase(Locale.US);
        String authority = port > 0 ? host + ":" + port : host;
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }

        if (host.equals("github.com") || host.equals("www.github.com")) {
            return github(path);
        }
        if (host.equals("gitlab.com") || host.equals("www.gitlab.com")) {
            return gitlab("https://" + host, path);
        }
        if (host.equals("codeberg.org") || host.equals("www.codeberg.org")) {
            return gitea("https://codeberg.org", path);
        }
        // Any other host is treated as a Gitea/Forgejo instance. That covers
        // Codeberg clones and self-hosted Forgejo, the case in issue #77.
        return gitea("https://" + authority, path);
    }

    private static ReleaseRepo github(String path) {
        String[] parts = clean(path).split("/");
        if (parts.length < 2) {
            return null;
        }
        String owner = validPart(parts[0]);
        String name = validPart(parts[1]);
        if (owner.isEmpty() || name.isEmpty()) {
            return null;
        }
        if (name.endsWith(".git")) {
            name = name.substring(0, name.length() - 4);
        }
        if (name.isEmpty()) {
            return null;
        }
        return new ReleaseRepo(Kind.GITHUB, "https://github.com", owner + "/" + name);
    }

    private static ReleaseRepo gitlab(String baseUrl, String path) {
        String[] parts = clean(path).split("/");
        if (parts.length < 2) {
            return null;
        }
        StringBuilder project = new StringBuilder();
        for (String part : parts) {
            if (part.equals("-") || part.equals("releases") || part.equals("tags")) {
                break;
            }
            String valid = validPart(part);
            if (valid.isEmpty()) {
                return null;
            }
            if (project.length() > 0) {
                project.append('/');
            }
            project.append(valid);
        }
        if (project.indexOf("/") < 0) {
            return null;
        }
        return new ReleaseRepo(Kind.GITLAB, baseUrl, project.toString());
    }

    private static ReleaseRepo gitea(String baseUrl, String path) {
        String[] parts = clean(path).split("/");
        if (parts.length < 2) {
            return null;
        }
        String owner = validPart(parts[0]);
        String name = validPart(parts[1]);
        if (owner.isEmpty() || name.isEmpty()) {
            return null;
        }
        if (name.endsWith(".git")) {
            name = name.substring(0, name.length() - 4);
        }
        return new ReleaseRepo(Kind.GITEA, baseUrl, owner + "/" + name);
    }

    private static String clean(String path) {
        String value = path;
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        int releases = value.indexOf("/releases");
        if (releases >= 0) {
            value = value.substring(0, releases);
        }
        int tags = value.indexOf("/tags");
        if (tags >= 0) {
            value = value.substring(0, tags);
        }
        return value;
    }

    private static String validPart(String value) {
        if (value == null) {
            return "";
        }
        String part = value.trim();
        if (part.endsWith(".git")) {
            part = part.substring(0, part.length() - 4);
        }
        if (part.isEmpty() || !part.matches("[A-Za-z0-9_.-]+")) {
            return "";
        }
        return part;
    }

    private static boolean looksLikeHost(String value) {
        int slash = value.indexOf('/');
        String first = slash < 0 ? value : value.substring(0, slash);
        return first.contains(".");
    }

    String apiBase() {
        switch (kind) {
            case GITLAB:
                return baseUrl + "/api/v4";
            case GITEA:
                return baseUrl + "/api/v1";
            case GITHUB:
            default:
                return "https://api.github.com";
        }
    }

    /** Short form for a source label. */
    String displayName() {
        if (kind == Kind.GITHUB) {
            return path;
        }
        return baseUrl.replace("https://", "") + "/" + path;
    }

    /** Short provider name for a badge. */
    String providerLabel() {
        switch (kind) {
            case GITLAB:
                return "GITLAB";
            case GITEA:
                return baseUrl.contains("codeberg.org") ? "CODEBERG" : "FORGEJO";
            case GITHUB:
            default:
                return "GITHUB";
        }
    }

    boolean isGitHub() {
        return kind == Kind.GITHUB;
    }
}
