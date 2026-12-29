package dev.skydroid;

import static dev.skydroid.OpenAiHttp.*;

import android.content.Context;
import android.net.Uri;
import java.util.*;
import java.util.function.Consumer;
import org.json.*;

/** One selected registration. Account operations are serialized and disabled during control. */
final class ChatAccount {
    static final class Model {
        final String slug, name, effort;
        Model(JSONObject spec) throws Exception {
            slug = spec.getString("slug");
            name = spec.optString("display_name", slug);
            JSONArray levels = spec.optJSONArray("supported_reasoning_levels");
            if (levels == null) levels = spec.optJSONArray("supported_reasoning_efforts");
            String choice = "";
            for (int i = 0; levels != null && i < levels.length(); i++) {
                JSONObject item = levels.optJSONObject(i);
                String level = item == null ? levels.optString(i) : item.optString("effort");
                if ("low".equals(level)) choice = level;
            }
            effort = choice;
        }
        public String toString() { return name; }
    }

    private final AccountStorage storage;
    private final JSONObject state, profiles;

    ChatAccount(Context context) throws Exception {
        storage = new AccountStorage(context);
        state = storage.load();
        if (!state.has("host")) {
            state.put("host", "urn:uuid:" + UUID.randomUUID()).put("profiles", new JSONObject());
            storage.save(state);
        }
        profiles = state.getJSONObject("profiles");
    }

    String active() { return state.optString("active", ""); }
    String host() throws JSONException { return state.getString("host"); }
    Map<String, String> accounts() {
        Map<String, String> labels = new LinkedHashMap<>();
        for (Iterator<String> it = profiles.keys(); it.hasNext();) {
            String id = it.next();
            labels.put(id, profiles.optJSONObject(id).optString("email", "ChatGPT")
                + " · " + id.substring(Math.max(0, id.length() - 5)));
        }
        return labels;
    }
    boolean connected(String id) {
        return profiles.has(id) && profiles.optJSONObject(id).has("access_token");
    }
    boolean matchesSubject(String subject) {
        JSONObject current = profiles.optJSONObject(active());
        return current != null && connected(active()) && subject != null && !subject.isEmpty()
            && subject.equals(current.optString("sub"));
    }

    void select(String id) throws Exception {
        if (!connected(id)) throw new Failure("Sign in to this account first.");
        storage.save(state.put("active", id));
    }

    void signIn(BrowserLogin attempt, String saved, Consumer<Uri> launch) throws Exception {
        beginSignIn(attempt, saved, launch);
        finishSignIn(attempt);
    }

    void beginSignIn(BrowserLogin attempt, String saved, Consumer<Uri> launch) throws Exception {
        String id = attempt.receive(state.getString("host"), saved, launch);
        // Keep the issued registration for a retry, even if the one-use code later expires.
        // Never replace credentials before checking the account's verified subject.
        if (saved == null && !profiles.has(id)) {
            try {
                profiles.put(id, new JSONObject().put("email", "Finish sign-in"));
                storage.save(state);
            } catch (Exception e) {
                throw new Failure("Your phone couldn’t save the sign-in. Check free space. (SAVE-CLIENT)");
            }
        }
    }

    void finishSignIn(BrowserLogin attempt) throws Exception {
        JSONObject tokens = attempt.exchange();
        String id = tokens.getString("client");
        JSONObject previous = profiles.getJSONObject(id);
        if (previous.has("sub") && !previous.getString("sub").equals(tokens.getString("sub")))
            throw new Failure("Sign in with the original ChatGPT account. (ACCOUNT)");
        validate(tokens);
        if (attempt.cancelled()) throw new Failure("Sign-in cancelled.");
        try {
            profiles.put(id, tokens);
            select(id);
        } catch (Exception e) {
            throw new Failure("Your phone couldn’t save the secure session. Check free space. (SAVE-SESSION)");
        }
    }

    private static void validate(JSONObject data) throws Exception {
        if (!Arrays.asList(data.optString("scope").split("\\s+")).contains(BrowserLogin.PLAN))
            throw new Failure("ChatGPT plan access wasn’t granted. Check the account you chose. (PLAN)");
        if (!(data.opt("access_token") instanceof String) || data.getString("access_token").trim().isEmpty()
            || !"Bearer".equalsIgnoreCase(data.optString("token_type", "Bearer")))
            throw new Failure("OpenAI didn’t return a usable session. Try again. (SESSION)");
        long seconds = data.optLong("expires_in", 0);
        if (seconds <= 0) throw new Failure("OpenAI didn’t return a valid session length. (LIFETIME)");
        data.put("expires", System.currentTimeMillis() / 1000 + seconds);
    }

    String token(OpenAiHttp http) throws Exception {
        JSONObject data = profiles.getJSONObject(active());
        if (System.currentTimeMillis() / 1000 + 60 >= data.getLong("expires")) {
            if (data.isNull("refresh_token")) throw new Failure("Sign in again to continue.");
            JSONObject fresh = http.read(ISSUER + "/api/accounts/oauth/token", null,
                form("grant_type", "refresh_token", "client_id", active(), "resource", RESOURCE,
                    "refresh_token", data.getString("refresh_token")));
            if (!fresh.has("scope")) fresh.put("scope", data.getString("scope"));
            validate(fresh);
            for (String key : new String[]{"scope","access_token","refresh_token","expires"})
                if (!fresh.isNull(key)) data.put(key, fresh.get(key));
            storage.save(state);
        }
        return data.getString("access_token");
    }

    List<Model> models() throws Exception {
        OpenAiHttp http = new OpenAiHttp();
        JSONArray list = http.read(RESOURCE + "/models", token(http), null).getJSONArray("models");
        List<Model> out = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.getJSONObject(i);
            if ("list".equals(item.optString("visibility"))) out.add(new Model(item));
        }
        if (out.isEmpty()) throw new Failure("No ChatGPT plan models are available.");
        return out;
    }

    void signOut() throws Exception {
        String id = active();
        JSONObject data = profiles.getJSONObject(id);
        boolean revoked = data.isNull("refresh_token");
        for (int i = 0; !revoked && i < 2; i++) {
            try {
                if (i > 0) Thread.sleep(750);
                new OpenAiHttp().read(ISSUER + "/api/accounts/oauth/revoke", null,
                    form("client_id", id, "token_type_hint", "refresh_token",
                        "token", data.getString("refresh_token")));
                revoked = true;
            } catch (Exception ignored) {}
        }
        profiles.put(id, new JSONObject().put("sub", data.getString("sub"))
            .put("email", data.optString("email", "ChatGPT")));
        state.remove("active");
        storage.save(state);
        if (!revoked)
            throw new Failure("Signed out locally. Remote revocation unconfirmed. Check ChatGPT settings.");
    }
}
