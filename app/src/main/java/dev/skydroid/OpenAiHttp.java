package dev.skydroid;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Consumer;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/** All traffic goes directly to the two fixed OpenAI origins. Never log server bodies. */
final class OpenAiHttp {
    static final String ISSUER = "https://auth.openai.com";
    static final String RESOURCE = "https://api.openai.com/v1";

    static final class Failure extends IOException {
        final int status;
        Failure(String safeMessage) { this(safeMessage, 0); }
        Failure(String safeMessage, int status) {
            super(safeMessage);
            this.status = status;
        }
    }

    static String form(String... fields) throws IOException {
        StringJoiner params = new StringJoiner("&");
        for (int i = 0; i < fields.length; i += 2)
            params.add(fields[i] + "=" + URLEncoder.encode(fields[i+1], "UTF-8"));
        return params.toString();
    }

    private volatile boolean cancelled;
    private volatile HttpsURLConnection current;

    void cancel() {
        cancelled = true;
        HttpsURLConnection c = current;
        if (c != null)
            new Thread(c::disconnect, "skydroid-cancel").start();
    }

    private BufferedReader open(String url, String bearer, String body, boolean stream)
        throws IOException {
        HttpsURLConnection c = (HttpsURLConnection) new URL(url).openConnection();
        current = c;
        if (cancelled) throw new InterruptedIOException();
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(12000);
        c.setReadTimeout(stream ? 40000 : 15000);
        c.setRequestProperty("Accept", stream ? "text/event-stream" : "application/json");
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
        if (body != null) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(bytes.length);
            c.setRequestProperty("Content-Type", stream ? "application/json" :
                "application/x-www-form-urlencoded");
            try (OutputStream out = c.getOutputStream()) { out.write(bytes); }
        }
        int status = c.getResponseCode();
        if (status == 429) throw new Failure("Usage limit reached. See Manage usage.", status);
        if (status == 401 || status == 403)
            throw new Failure("OpenAI denied access. Check plan access and sign in again.", status);
        if (status != 200)
            throw new Failure("OpenAI " + new URL(url).getPath() + " HTTP " + status + ".", status);
        return new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
    }

    private void disconnect() {
        HttpsURLConnection c = current;
        current = null;
        if (c != null) c.disconnect();
    }

    JSONObject read(String url, String bearer, String body) throws Exception {
        try (BufferedReader r = open(url, bearer, body, false)) {
            char[] buf = new char[8192];
            StringBuilder value = new StringBuilder();
            for (int n; (n = r.read(buf)) != -1;) {
                value.append(buf, 0, n);
                if (value.length() > 4194304) throw new IOException();
            }
            return value.length() == 0 ? new JSONObject() : new JSONObject(value.toString());
        } finally {
            disconnect();
        }
    }

    String responses(String token, JSONObject request) throws Exception {
        return responses(token, request, null);
    }

    String responses(String token, JSONObject request, Consumer<String> progress) throws Exception {
        try (BufferedReader in = open(RESOURCE + "/responses", token, request.toString(), true)) {
            return readPlan(in, progress);
        } finally {
            disconnect();
        }
    }

    static String readPlan(BufferedReader in) throws Exception {
        return readPlan(in, null);
    }

    static String readPlan(BufferedReader in, Consumer<String> progress) throws Exception {
        StringBuilder plan = new StringBuilder();
        for (String line; (line = in.readLine()) != null;) {
            if (!line.startsWith("data:")) continue;
            String data = line.substring(5).trim();
            if ("[DONE]".equals(data)) break;
            JSONObject event = new JSONObject(data);
            switch (event.getString("type")) {
                case "response.output_text.delta":
                    plan.append(event.getString("delta"));
                    if (plan.length() > 8192) throw new Failure("The response was too long.");
                    if (progress != null) progress.accept(plan.toString());
                    break;
                case "response.completed":
                    if (plan.length() > 0 && "completed".equals(
                        event.getJSONObject("response").getString("status"))) return plan.toString();
                    throw new Failure("No usable plan returned.");
                case "response.refusal.delta":
                case "error":
                case "response.failed":
                case "response.incomplete":
                    throw new Failure("OpenAI could not complete this request.");
            }
        }
        throw new Failure("Stream ended before completion.");
    }
}
