package dev.skydroid;

import static dev.skydroid.OpenAiHttp.*;

import android.net.Uri;
import android.os.SystemClock;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.RSAPublicKeySpec;
import java.util.*;
import java.util.function.Consumer;
import javax.net.ssl.SSLException;
import org.json.*;

/** One browser authorization attempt. No webview, embedded secret or desktop token. */
final class BrowserLogin implements Closeable {
    private static final String REGISTER = "dynamic_agent_client";
    static final String PLAN = "chatgpt.tokens.use.direct";
    private static final SecureRandom RANDOM = new SecureRandom();
    private final String state = random(), nonce = random(), verifier = random();
    private final OpenAiHttp http = new OpenAiHttp();
    interface Request {
        JSONObject read(String url, String body) throws Exception;
    }
    private final Request request;
    private final boolean preview;
    private String redirect, issued;
    private volatile String code;
    BrowserLogin() { this(false, null); }
    static BrowserLogin forPreview() { return new BrowserLogin(true, null); }
    BrowserLogin(boolean preview, Request request) {
        this.preview = preview;
        this.request = request == null ? (url, body) -> http.read(url, null, body) : request;
    }
    private volatile ServerSocket listener;
    private volatile boolean cancelled;
    private volatile boolean authTab;

    void useAuthTab(boolean enabled) { authTab = enabled; }

    private static String base64(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }
    private static String random() {
        byte[] value = new byte[32];
        RANDOM.nextBytes(value);
        return base64(value);
    }

    boolean cancelled() { return cancelled; }

    public void close() {
        cancelled = true;
        code = null;
        http.cancel();
        try {
            ServerSocket s = listener;
            if (s != null) s.close();
        } catch (IOException ignored) {}
    }

    /** Only the client ID leaves the attempt. Never pass an OAuth code through an Android Intent. */
    String receive(String host, String saved, Consumer<Uri> open) throws Exception {
        if (listener != null || cancelled) throw new Failure("Start a new sign-in. (START)");
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            listener = server;
            if (cancelled) throw new IOException();
            redirect = "http://127.0.0.1:" + server.getLocalPort() + "/auth/callback";
            String challenge = base64(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            String params = form("client_id", saved == null ? REGISTER : saved,
                "response_type", "code", "redirect_uri", redirect, "state", state,
                "nonce", nonce, "code_challenge_method", "S256", "code_challenge", challenge,
                "ext_agent_host_id", host, "resource", RESOURCE,
                "scope", "openid profile email offline_access resource.invoke " + PLAN);
            if (saved == null) params += "&agent_name_hint=SkyDroid";
            open.accept(Uri.parse(ISSUER + "/api/accounts/authorize?" + params));
            Uri result = callback(server);
            issued = result.getQueryParameter("client_id");
            if (issued == null) issued = saved;
            if (issued == null || !issued.matches("[A-Za-z0-9_-]{1,256}") ||
                REGISTER.equals(issued) || (saved != null && !saved.equals(issued)))
                throw new Failure("OpenAI returned a different or missing registration. (CLIENT)");
            if (cancelled) throw new InterruptedIOException();
            code = result.getQueryParameter("code");
            return issued;
        }
    }

    /** Exchange a one-use code exactly once, even if the network fails after sending it. */
    synchronized JSONObject exchange() throws Exception {
        String grant = code;
        code = null;
        if (cancelled || grant == null || issued == null)
            throw new Failure("Sign-in expired. Please try again. (EXCHANGE-NEW)");
        JSONObject tokens;
        try {
            tokens = request.read(ISSUER + "/api/accounts/oauth/token",
                form("grant_type", "authorization_code", "code", grant, "client_id", issued,
                    "code_verifier", verifier, "redirect_uri", redirect, "resource", RESOURCE));
        } catch (Exception e) {
            throw requestFailure("EXCHANGE", e);
        }
        if (!(tokens.opt("id_token") instanceof String) || tokens.optString("id_token").isEmpty())
            throw new Failure("OpenAI didn’t return an identity token. Try again. (IDENTITY)");
        if (cancelled) throw new InterruptedIOException();
        JSONObject keys = signingKeys();
        JSONObject claims = verify(tokens.getString("id_token"), issued, nonce, keys);
        if (cancelled) throw new InterruptedIOException();
        return tokens.put("client", issued).put("sub", claims.getString("sub"))
            .put("email", claims.optString("email", "ChatGPT"));
    }

    private JSONObject signingKeys() throws Exception {
        // Only this public GET is safe to repeat after an interrupted connection.
        for (int i = 0; ; i++) {
            if (cancelled) throw new InterruptedIOException();
            try {
                return request.read(ISSUER + "/.well-known/jwks.json", null);
            } catch (Exception e) {
                boolean transientError = e instanceof Failure
                    ? ((Failure) e).status >= 500
                    : e instanceof IOException && !(e instanceof SSLException);
                if (cancelled || i != 0 || !transientError) throw requestFailure("KEYS", e);
                Thread.sleep(450);
            }
        }
    }

    // Never include a provider body, a URL or an exception message in an account error.
    static Failure requestFailure(String stage, Exception e) {
        int status = e instanceof Failure ? ((Failure) e).status : 0;
        if (status == 400 && "EXCHANGE".equals(stage))
            return new Failure("OpenAI couldn’t accept this sign-in. Start again. (EXCHANGE-400)");
        if (status == 429) return new Failure("Too many attempts. Try again later. (" + stage + "-429)");
        if (status > 0) return new Failure("OpenAI couldn’t complete sign-in. (" + stage + "-" + status + ")");
        if (e instanceof SSLException)
            return new Failure("A secure connection failed. Check your date and network. (" + stage + "-TLS)");
        if (e instanceof JSONException)
            return new Failure("OpenAI returned an unexpected reply. Try again. (" + stage + "-FORMAT)");
        String why = e instanceof UnknownHostException ? "DNS" :
            e instanceof SocketTimeoutException ? "TIMEOUT" : e instanceof IOException ? "NETWORK" : "FAILED";
        return new Failure("Couldn’t reach OpenAI. Check your connection and retry. (" + stage + "-" + why + ")");
    }

    private Uri callback(ServerSocket server) throws Exception {
        long end = SystemClock.elapsedRealtime() + 600000;
        while (!cancelled && SystemClock.elapsedRealtime() < end) {
            server.setSoTimeout((int) Math.max(1, end - SystemClock.elapsedRealtime()));
            try (Socket peer = server.accept()) {
                peer.setSoTimeout(2000);
                BufferedReader in = new BufferedReader(new InputStreamReader(
                    peer.getInputStream(), StandardCharsets.US_ASCII));
                StringBuilder line = new StringBuilder();
                for (int ch; line.length() < 16384 && (ch = in.read()) >= 0 && ch != '\r';)
                    line.append((char) ch);
                String[] parts = line.toString().split(" ");
                if (line.length() >= 16384 || parts.length != 3 || !"GET".equals(parts[0]) ||
                    !parts[1].startsWith("/auth/callback?")) continue;
                Uri uri = Uri.parse("http://127.0.0.1" + parts[1]);
                if (!uri.getQueryParameters("state").equals(Collections.singletonList(state)))
                    continue;
                boolean ok = !uri.getQueryParameterNames().contains("error")
                    && uri.getQueryParameters("code").size() == 1
                    && !uri.getQueryParameter("code").isEmpty()
                    && uri.getQueryParameters("client_id").size() <= 1;
                try { peer.getOutputStream().write(preview ? returnToSkyDroid(ok, authTab) : returnPage(ok, false)); }
                catch (IOException ignored) {}
                if (!ok) throw new Failure("ChatGPT permission declined or missing.");
                return uri;
            } catch (SocketTimeoutException ignored) {}
        }
        throw new Failure("Sign-in timed out. Please try again.");
    }

    /** The browser receives only a fixed navigation signal after the state check.
     * The code stays on loopback. Incoming intents never decide whether a login succeeded. */
    static byte[] returnToSkyDroid(boolean ok, boolean authTab) {
        if (!authTab) return returnPage(ok, true);
        String headers = "HTTP/1.1 303 See Other\r\nLocation: skydroid-auth://signin/return\r\n"
            + "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n"
            + "Content-Length: 0\r\nConnection: close\r\n\r\n";
        return headers.getBytes(StandardCharsets.US_ASCII);
    }

    /** A user gesture can bring the preview to the foreground. The link carries no login data. */
    static byte[] returnPage(boolean ok, boolean preview) {
        String scriptNonce = random();
        String html = "<!doctype html><html lang=en><head><meta charset=utf-8>"
            + "<meta name=viewport content='width=device-width,initial-scale=1'><title>SkyDroid</title>"
            + "<script nonce='" + scriptNonce + "'>history.replaceState(null,'','/auth/received')</script>"
            + "<style>body{margin:0;background:#162330;color:#f1fbff;font:17px/1.5 system-ui,sans-serif}"
            + "main{margin:16vh auto 0;padding:0 28px;max-width:360px;text-align:center}"
            + "b{color:#8cc2ff}h1{font-size:29px;line-height:1.2;margin:20px 0 12px}"
            + "p{color:#c1d6e2;margin:0 auto 26px}a{display:block;padding:15px 10px;background:#85c2ff;"
            + "color:#162330;font-weight:600;border-radius:40px;text-decoration:none}"
            + "small{display:block;color:#aec9d3;margin-top:18px}</style></head><body><main><b>SkyDroid</b><h1>"
            + (ok ? "Finish in SkyDroid</h1><p>Return to the app to check what OpenAI approved.</p>"
                  : "Sign-in cancelled</h1><p>Return to SkyDroid to see the result.</p>")
            + (preview ? "<a rel=noreferrer href='intent://signin/return#Intent;scheme=skydroid-auth;"
                + "package=dev.skydroid;end'>Return to SkyDroid</a>" : "")
            + "<small>If the button stays here, close this tab with × or switch back to SkyDroid.</small></main></body></html>";
        String headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n"
            + "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n"
            + "Content-Security-Policy: default-src 'none'; frame-ancestors 'none'; base-uri 'none'; "
            + "style-src 'unsafe-inline'; script-src 'nonce-" + scriptNonce + "'\r\n"
            + "Content-Length: " + html.getBytes(StandardCharsets.UTF_8).length + "\r\nConnection: close\r\n\r\n";
        return (headers + html).getBytes(StandardCharsets.UTF_8);
    }

    static JSONObject verify(String jwt, String client, String expectedNonce, JSONObject keys)
        throws Exception {
        try {
            return verifyIdentity(jwt, client, expectedNonce, keys);
        } catch (Failure e) {
            throw e;
        } catch (JSONException | IllegalArgumentException e) {
            throw identityError("FORMAT");
        } catch (GeneralSecurityException e) {
            throw identityError("SIGNATURE");
        }
    }

    private static Failure identityError(String reason) {
        return new Failure("Couldn’t verify your ChatGPT identity. Try again. (VERIFY-" + reason + ")");
    }

    private static JSONObject verifyIdentity(String jwt, String client, String expectedNonce, JSONObject keys)
        throws Exception {
        JSONObject claims = signedClaims(jwt, keys);
        boolean match = client.equals(claims.opt("aud"));
        JSONArray audience = claims.optJSONArray("aud");
        if (audience != null) {
            for (int j = 0; j < audience.length(); j++)
                if (client.equals(audience.opt(j))) match = true;
            if (audience.length() > 1 && !claims.has("azp")) match = false;
        }
        if (!match || (claims.has("azp") && !client.equals(claims.opt("azp"))))
            throw identityError("AUDIENCE");
        if (!ISSUER.equals(claims.opt("iss"))) throw identityError("ISSUER");
        if (!expectedNonce.equals(claims.opt("nonce"))) throw identityError("NONCE");
        if (claims.optLong("exp") <= System.currentTimeMillis() / 1000)
            throw new Failure("Sign-in expired. Check automatic date and time, then retry. (VERIFY-TIME)");
        if (!(claims.opt("sub") instanceof String) || claims.getString("sub").trim().isEmpty())
            throw identityError("SUBJECT");
        return claims;
    }

    // Shared signature verification only. Callers must also check their own issuer, audience,
    // authorized client, expiration and subject before using any of the returned fields.
    static JSONObject signedClaims(String jwt, JSONObject keys) throws Exception {
        String[] part = jwt.split("\\.", -1);
        if (part.length != 3) throw identityError("FORMAT");
        Base64.Decoder decode = Base64.getUrlDecoder();
        JSONObject header = new JSONObject(new String(decode.decode(part[0]), StandardCharsets.UTF_8));
        if (!"RS256".equals(header.opt("alg"))) throw identityError("ALGORITHM");
        if (!(header.opt("kid") instanceof String) || header.optString("kid").isEmpty())
            throw identityError("KEY");
        JSONArray list = keys.getJSONArray("keys");
        for (int i = 0; i < list.length(); i++) {
            JSONObject key = list.getJSONObject(i);
            if (!header.getString("kid").equals(key.optString("kid")) ||
                !"RSA".equals(key.optString("kty")) || !"sig".equals(key.optString("use", "sig")) ||
                !"RS256".equals(key.optString("alg", "RS256"))) continue;
            RSAPublicKeySpec spec = new RSAPublicKeySpec(
                new BigInteger(1, decode.decode(key.getString("n"))),
                new BigInteger(1, decode.decode(key.getString("e"))));
            Signature signature = Signature.getInstance("SHA256withRSA");
            signature.initVerify(KeyFactory.getInstance("RSA").generatePublic(spec));
            signature.update((part[0] + "." + part[1]).getBytes(StandardCharsets.US_ASCII));
            if (!signature.verify(decode.decode(part[2]))) throw identityError("SIGNATURE");
            return new JSONObject(new String(decode.decode(part[1]), StandardCharsets.UTF_8));
        }
        throw identityError("KEY");
    }
}
