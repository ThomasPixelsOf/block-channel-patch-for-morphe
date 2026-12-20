package app.morphe.extension.youtube.blocklist;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Route;
import app.morphe.extension.youtube.patches.utils.requests.ChannelSearchRoutes;

/**
 * Searches YouTube for channels by name. The request is sent without any account
 * credentials, the same way the channel search of Morphe is.
 */
public final class ChannelSearchClient {

    public static final class Result {
        public final String id;
        public final String name;
        public final String handle;
        public final String details;
        public final String avatarUrl;

        Result(String id, String name, String handle, String details, String avatarUrl) {
            this.id = id;
            this.name = name;
            this.handle = handle;
            this.details = details;
            this.avatarUrl = avatarUrl;
        }

        public BlocklistStore.Channel toChannel() {
            return new BlocklistStore.Channel(id, name, handle, avatarUrl, true);
        }
    }

    private static final Route.CompiledRoute SEARCH = new Route(
            Route.Method.POST,
            "search?prettyPrint=false"
    ).compile();

    /** Search filter that only returns channels. */
    private static final String CHANNELS_ONLY_PARAMS = "EgIQAg%3D%3D";

    private static final String CLIENT_NAME = "MWEB";
    private static final String CLIENT_VERSION = "2.20250101.00.00";

    private ChannelSearchClient() {
    }

    /**
     * Blocking call, must not run on the main thread.
     *
     * @return The channels found, or null if the request failed.
     */
    @Nullable
    public static List<Result> search(@NonNull String query) {
        Utils.verifyOffMainThread();
        try {
            Locale locale = Locale.getDefault();
            JSONObject client = new JSONObject()
                    .put("clientName", CLIENT_NAME)
                    .put("clientVersion", CLIENT_VERSION)
                    .put("hl", locale.getLanguage().isEmpty() ? "en" : locale.getLanguage())
                    .put("gl", locale.getCountry().isEmpty() ? "US" : locale.getCountry());
            JSONObject body = new JSONObject()
                    .put("context", new JSONObject().put("client", client))
                    .put("query", query)
                    .put("params", CHANNELS_ONLY_PARAMS);

            JSONObject response = ChannelSearchRoutes.fetch(
                    SEARCH, body.toString().getBytes(StandardCharsets.UTF_8));
            if (response == null) return null;

            List<Result> results = new ArrayList<>();
            collectChannels(response, results);
            return results;
        } catch (JSONException ex) {
            Logger.printException(() -> "Channel search failure", ex);
            return null;
        }
    }

    private static final Route.CompiledRoute BROWSE = new Route(
            Route.Method.POST,
            "browse?prettyPrint=false"
    ).compile();

    private static final java.util.regex.Pattern VIDEO_COUNT =
            java.util.regex.Pattern.compile("(\\d[\\d,]*) videos?\\b");

    /**
     * Blocking call, must not run on the main thread. Reads the list of the channel's uploads
     * (its "UU" playlist), whose header gives the exact number of videos. Asked in English so the
     * number has a known format.
     *
     * @return the number of public videos of the channel, or -1 if it could not be read.
     */
    public static long uploadsCount(@NonNull String channelId) {
        long[] stats = uploadsStats(channelId);
        return stats == null ? -1 : stats[0];
    }

    /** Durations on the thumbnails of the uploads list, like 9:49 or 1:02:03. */
    private static final java.util.regex.Pattern DURATION = java.util.regex.Pattern.compile(
            "\"thumbnailBadgeViewModel\":\\{\"text\":\"(\\d{1,3}(?::\\d{2}){1,2})\"");

    /**
     * Blocking call, must not run on the main thread.
     *
     * @return {number of public videos, average length in seconds of the latest ones (0 if unknown)},
     *         or null if it could not be read.
     */
    @Nullable
    public static long[] uploadsStats(@NonNull String channelId) {
        Utils.verifyOffMainThread();
        if (!channelId.startsWith("UC") || channelId.length() != 24) return null;
        try {
            JSONObject client = new JSONObject()
                    .put("clientName", CLIENT_NAME)
                    .put("clientVersion", CLIENT_VERSION)
                    .put("hl", "en")
                    .put("gl", "US");
            JSONObject body = new JSONObject()
                    .put("context", new JSONObject().put("client", client))
                    .put("browseId", "VLUU" + channelId.substring(2));

            JSONObject response = ChannelSearchRoutes.fetch(
                    BROWSE, body.toString().getBytes(StandardCharsets.UTF_8));
            if (response == null) return null;
            String raw = response.toString();
            // The number and the word can be separate runs of text: join them first.
            String text = raw.replace("\"},{\"text\":\"", "");
            java.util.regex.Matcher matcher = VIDEO_COUNT.matcher(text);
            // A channel without public videos has no count.
            long count = matcher.find() ? Long.parseLong(matcher.group(1).replace(",", "")) : 0;

            // The first page lists the latest videos with their length: their average stands for the channel.
            long seconds = 0, measured = 0;
            java.util.regex.Matcher duration = DURATION.matcher(raw);
            while (duration.find()) {
                long value = 0;
                for (String part : duration.group(1).split(":")) value = value * 60 + Long.parseLong(part);
                seconds += value;
                measured++;
            }
            return new long[]{count, measured == 0 ? 0 : seconds / measured};
        } catch (Exception ex) {
            Logger.printDebug(() -> "Uploads count failure", ex);
            return null;
        }
    }

    /** The "Channels" tab of a channel page, where its owner lists their other channels. */
    private static final String CHANNELS_TAB_PARAMS = "EghjaGFubmVscw%3D%3D";

    /**
     * Blocking call, must not run on the main thread.
     *
     * @return The channels that the owner of a channel lists on its "Channels" tab, without the channel
     *         itself, or null if the request failed.
     */
    @Nullable
    public static List<Result> featuredChannels(@NonNull String channelId) {
        Utils.verifyOffMainThread();
        try {
            Locale locale = Locale.getDefault();
            JSONObject client = new JSONObject()
                    .put("clientName", CLIENT_NAME)
                    .put("clientVersion", CLIENT_VERSION)
                    .put("hl", locale.getLanguage().isEmpty() ? "en" : locale.getLanguage())
                    .put("gl", locale.getCountry().isEmpty() ? "US" : locale.getCountry());
            JSONObject body = new JSONObject()
                    .put("context", new JSONObject().put("client", client))
                    .put("browseId", channelId)
                    .put("params", CHANNELS_TAB_PARAMS);

            JSONObject response = ChannelSearchRoutes.fetch(
                    BROWSE, body.toString().getBytes(StandardCharsets.UTF_8));
            if (response == null) return null;

            List<Result> all = new ArrayList<>();
            collectChannels(response, all);

            // The same channel can be listed twice.
            List<Result> results = new ArrayList<>();
            for (Result result : all) {
                boolean known = result.id.equals(channelId);
                for (Result added : results) known |= added.id.equals(result.id);
                if (!known) results.add(result);
            }
            return results;
        } catch (JSONException ex) {
            Logger.printException(() -> "Featured channels failure", ex);
            return null;
        }
    }

    /**
     * The response nests the channel cards at a depth that changes between layouts,
     * so the whole tree is walked for them.
     */
    private static void collectChannels(Object node, List<Result> results) {
        if (node instanceof JSONObject) {
            JSONObject object = (JSONObject) node;
            JSONObject card = object.optJSONObject("compactChannelRenderer");
            if (card != null) {
                Result result = parseCard(card);
                if (result != null) results.add(result);
            }
            for (Iterator<String> keys = object.keys(); keys.hasNext(); ) {
                collectChannels(object.opt(keys.next()), results);
            }
        } else if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0, length = array.length(); i < length; i++) {
                collectChannels(array.opt(i), results);
            }
        }
    }

    @Nullable
    private static Result parseCard(JSONObject card) {
        String id = card.optString("channelId");
        String name = text(card.optJSONObject("title"));
        if (id.isEmpty() || name.isEmpty()) return null;

        // The response puts the @handle in the subscriber field, and the subscribers in the video field.
        String handle = text(card.optJSONObject("subscriberCountText"));
        String details = text(card.optJSONObject("videoCountText"));

        String avatar = "";
        JSONObject thumbnail = card.optJSONObject("thumbnail");
        JSONArray thumbnails = thumbnail == null ? null : thumbnail.optJSONArray("thumbnails");
        if (thumbnails != null && thumbnails.length() > 0) {
            avatar = thumbnails.optJSONObject(thumbnails.length() - 1).optString("url");
            if (avatar.startsWith("//")) avatar = "https:" + avatar;
        }
        return new Result(id, name, handle, details, avatar);
    }

    @NonNull
    private static String text(@Nullable JSONObject textObject) {
        if (textObject == null) return "";
        String simple = textObject.optString("simpleText");
        if (!simple.isEmpty()) return simple;

        JSONArray runs = textObject.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder builder = new StringBuilder();
        for (int i = 0, length = runs.length(); i < length; i++) {
            builder.append(runs.optJSONObject(i).optString("text"));
        }
        return builder.toString();
    }
}
