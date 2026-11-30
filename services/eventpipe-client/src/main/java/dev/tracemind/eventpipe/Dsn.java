package dev.tracemind.eventpipe;

import java.net.URI;

/** {@code http://<public_key>@host[:port][/prefix]/<project_id>} → ingest URL and key, as in eventpipe's dsn.py. */
public record Dsn(URI ingestUrl, String publicKey, String projectId) {

    public static Dsn parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("empty DSN");
        }
        URI uri = URI.create(raw.strip());
        String scheme = uri.getScheme();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("DSN must use http or https");
        }
        String key = uri.getRawUserInfo();
        if (key == null || key.isBlank() || key.contains(":")) {
            throw new IllegalArgumentException("DSN needs a public key: http://<key>@host/<project>");
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("DSN needs a host");
        }
        String path = uri.getPath() == null ? "" : uri.getPath().replaceAll("/+$", "");
        int slash = path.lastIndexOf('/');
        String project = slash < 0 ? "" : path.substring(slash + 1);
        if (!project.matches("\\d+")) {
            throw new IllegalArgumentException("DSN must end in a numeric project id");
        }
        String authority = uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
        URI ingest = URI.create(scheme + "://" + authority + path.substring(0, slash) + "/api/" + project + "/events/");
        return new Dsn(ingest, key, project);
    }

    public String authHeader() {
        return "EventPipe key=" + publicKey + ", version=1, client=" + EventBuilder.SDK_NAME + "/"
                + EventBuilder.SDK_VERSION;
    }

    @Override
    public String toString() {
        return "Dsn[" + ingestUrl + ", key=***]";
    }
}
