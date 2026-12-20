package app.morphe.extension.youtube.blocklist;

import static app.morphe.extension.shared.StringRef.str;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceFragment;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toolbar;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import app.morphe.extension.shared.requests.Requester;
import app.morphe.extension.shared.theme.ThemeUtils;
import app.morphe.extension.youtube.settings.Settings;

/**
 * The blocklist screen: search for a channel and block it, manage the blocked channels,
 * and manage the blocked words. Built in code so it needs no extra layout resources.
 */
@SuppressWarnings("deprecation")
public class BlocklistFragment extends PreferenceFragment {

    private static final int TAB_SEARCH = 0;
    private static final int TAB_BLOCKED = 1;
    private static final int TAB_WORDS = 2;
    private static final int TAB_LOG = 3;

    private static final int REQUEST_EXPORT = 7101;
    private static final int REQUEST_IMPORT = 7102;
    private static final int REQUEST_EXPORT_LOG = 7103;

    private static final int ACCENT = 0xFF3EA6FF;
    private static final long SEARCH_DELAY_MILLISECONDS = 450;
    private static final int MINIMUM_QUERY_LENGTH = 2;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> selectedIds = new LinkedHashSet<>();
    private List<ChannelSearchClient.Result> results = new ArrayList<>();
    private String status = "";
    private int searchGeneration;
    private Runnable pendingSearch;
    private int tab = TAB_SEARCH;

    private Context context;
    private int foreground;
    private int muted;
    private TextView[] tabViews;
    private LinearLayout inputRow;
    private EditText input;
    private Button addButton;
    private LinearLayout list;
    private LinearLayout footer;

    @Nullable
    private TextView toolbarButton;

    /**
     * Injection point. The title of the blocklist entry of the app settings, translated: the app
     * reads the title of its own entries from its resources, which only hold the English text.
     */
    public static String getRootTitle() {
        return str("morphe_blocklist_root_title");
    }

    // region Toolbar

    /**
     * Called by the settings activity once its toolbar exists, which is before this view is created.
     */
    public void onToolbarReady(@NonNull Toolbar toolbar) {
        toolbar.setTitle(str("morphe_blocklist_screen_title"));

        Context toolbarContext = toolbar.getContext();
        TextView button = new TextView(toolbarContext);
        button.setTextSize(16);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextColor(ACCENT);
        button.setPadding(dp(toolbarContext, 12), dp(toolbarContext, 8), dp(toolbarContext, 12), dp(toolbarContext, 8));
        button.setOnClickListener(v -> blockSelected());

        Toolbar.LayoutParams params = new Toolbar.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        params.setMarginEnd(dp(toolbarContext, 8));
        toolbar.addView(button, params);

        toolbarButton = button;
        updateToolbarButton();
    }

    private void updateToolbarButton() {
        TextView button = toolbarButton;
        if (button == null) return;

        final int count = selectedIds.size();
        button.setVisibility(tab == TAB_SEARCH ? View.VISIBLE : View.GONE);
        button.setText(str("morphe_blocklist_block_button", count));
        button.setEnabled(count > 0);
        button.setAlpha(count > 0 ? 1f : 0.4f);
    }

    private void blockSelected() {
        if (selectedIds.isEmpty()) return;

        int blocked = 0;
        ChannelSearchClient.Result lastBlocked = null;
        for (ChannelSearchClient.Result result : results) {
            if (selectedIds.contains(result.id)) {
                BlocklistStore.blockChannel(result.toChannel());
                blocked++;
                lastBlocked = result;
            }
        }
        // One channel blocked: offer its other channels too. With several, the user already chose.
        if (blocked == 1) RelatedChannels.suggestAfterBlock(lastBlocked.id, lastBlocked.name);
        selectedIds.clear();
        Utils.showToastShort(str("morphe_blocklist_channels_blocked_toast", blocked));
        renderList();
        updateToolbarButton();
    }

    // endregion

    // region Views

    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        context = inflater.getContext();
        foreground = ThemeUtils.getAppForegroundColor();
        muted = (foreground & 0x00FFFFFF) | 0x99000000;

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ThemeUtils.getAppBackgroundColor());

        root.addView(createEnableRow());
        root.addView(createTabs());
        root.addView(createInputRow());

        ScrollView scroll = new ScrollView(context);
        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(4), 0, dp(24));
        scroll.addView(list, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(createFooter());

        status = str("morphe_blocklist_search_start");
        refresh();
        return root;
    }

    @Override
    public void onDestroyView() {
        BlocklistVideoCounts.setListener(null);
        savedCardText = null;
        savedCardProgress = null;
        handler.removeCallbacksAndMessages(null);
        searchGeneration++;
        super.onDestroyView();
    }

    private View createEnableRow() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(16), dp(10));

        TextView label = new TextView(context);
        label.setText(str("morphe_blocklist_enabled_title"));
        label.setTextSize(16);
        label.setTextColor(foreground);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch toggle = new Switch(context);
        toggle.setChecked(Settings.BLOCKLIST_ENABLED.get());
        toggle.setOnCheckedChangeListener((button, checked) -> Settings.BLOCKLIST_ENABLED.save(checked));
        row.addView(toggle);
        return row;
    }

    private View createTabs() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);

        String[] titles = {
                str("morphe_blocklist_tab_search"),
                str("morphe_blocklist_tab_blocked"),
                str("morphe_blocklist_tab_words"),
                str("morphe_blocklist_tab_log")
        };
        tabViews = new TextView[titles.length];
        for (int i = 0; i < titles.length; i++) {
            final int index = i;
            TextView view = new TextView(context);
            view.setText(titles[i]);
            view.setTextSize(15);
            view.setGravity(Gravity.CENTER);
            view.setPadding(dp(8), dp(12), dp(8), dp(12));
            view.setOnClickListener(v -> selectTab(index));
            tabViews[i] = view;
            row.addView(view, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return row;
    }

    private View createInputRow() {
        inputRow = new LinearLayout(context);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(dp(16), dp(8), dp(16), dp(8));

        input = new EditText(context);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setTextColor(foreground);
        input.setHintTextColor(muted);
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (tab == TAB_SEARCH) scheduleSearch(s.toString().strip());
            }
        });
        input.setOnEditorActionListener((view, actionId, event) -> {
            if (tab == TAB_WORDS) addWordFromInput();
            return tab == TAB_WORDS;
        });
        inputRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        addButton = new Button(context);
        addButton.setText(str("morphe_blocklist_words_add"));
        addButton.setOnClickListener(v -> addWordFromInput());
        inputRow.addView(addButton);
        return inputRow;
    }

    private View createFooter() {
        footer = new LinearLayout(context);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setPadding(dp(12), dp(8), dp(12), dp(8));

        Button export = new Button(context);
        export.setText(str("morphe_blocklist_export_button"));
        export.setOnClickListener(v -> startExport());
        footer.addView(export, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button importButton = new Button(context);
        importButton.setText(str("morphe_blocklist_import_button"));
        importButton.setOnClickListener(v -> startImport());
        footer.addView(importButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return footer;
    }

    // region Export and import

    private void startExport() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json")
                .putExtra(Intent.EXTRA_TITLE, "liste-de-blocage.json");
        startActivityForResult(intent, REQUEST_EXPORT);
    }

    private void startImport() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        startActivityForResult(intent, REQUEST_IMPORT);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;

        Uri uri = data.getData();
        try {
            if (requestCode == REQUEST_EXPORT) {
                try (OutputStream stream = context.getContentResolver().openOutputStream(uri, "wt")) {
                    if (stream == null) throw new IOException("No output stream");
                    stream.write(BlocklistStore.exportJson().getBytes(StandardCharsets.UTF_8));
                }
                Utils.showToastShort(str("morphe_blocklist_export_done_toast"));
            } else if (requestCode == REQUEST_EXPORT_LOG) {
                try (OutputStream stream = context.getContentResolver().openOutputStream(uri, "wt")) {
                    if (stream == null) throw new IOException("No output stream");
                    stream.write(BlocklistLog.exportText().getBytes(StandardCharsets.UTF_8));
                }
                Utils.showToastShort(str("morphe_blocklist_log_exported_toast"));
            } else if (requestCode == REQUEST_IMPORT) {
                String json;
                try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
                    if (stream == null) throw new IOException("No input stream");
                    // A list of thousands of channels is well under this; a bigger file is not one of ours.
                    byte[] bytes = stream.readNBytes(BlocklistStore.MAX_IMPORT_BYTES + 1);
                    if (bytes.length > BlocklistStore.MAX_IMPORT_BYTES) throw new JSONException("File too big");
                    json = new String(bytes, StandardCharsets.UTF_8);
                }
                int[] added = BlocklistStore.importJson(json);
                Utils.showToastLong(str("morphe_blocklist_import_done_toast", added[0], added[1]));
                renderList();
            }
        } catch (JSONException ex) {
            Utils.showToastLong(str("morphe_blocklist_import_invalid_toast"));
        } catch (Exception ex) {
            Logger.printException(() -> "Blocklist export or import failure", ex);
            Utils.showToastLong(str("morphe_blocklist_export_failed_toast"));
        }
    }

    // endregion

    private void selectTab(int newTab) {
        if (tab == newTab) return;
        tab = newTab;
        input.setText("");
        refresh();
    }

    /**
     * Updates everything that depends on the selected tab.
     */
    private void refresh() {
        for (int i = 0; i < tabViews.length; i++) {
            boolean selected = i == tab;
            tabViews[i].setTextColor(selected ? ACCENT : muted);
            tabViews[i].setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }

        inputRow.setVisibility(tab == TAB_SEARCH || tab == TAB_WORDS ? View.VISIBLE : View.GONE);
        footer.setVisibility(tab == TAB_BLOCKED || tab == TAB_WORDS ? View.VISIBLE : View.GONE);
        addButton.setVisibility(tab == TAB_WORDS ? View.VISIBLE : View.GONE);
        input.setHint(str(tab == TAB_WORDS ? "morphe_blocklist_words_hint" : "morphe_blocklist_search_hint"));
        updateToolbarButton();
        renderList();
    }

    // endregion

    // region Search

    private void scheduleSearch(String query) {
        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        searchGeneration++;

        if (query.length() < MINIMUM_QUERY_LENGTH) {
            results = new ArrayList<>();
            status = str("morphe_blocklist_search_start");
            renderList();
            return;
        }

        pendingSearch = () -> runSearch(query);
        handler.postDelayed(pendingSearch, SEARCH_DELAY_MILLISECONDS);
    }

    private void runSearch(String query) {
        final int generation = ++searchGeneration;
        status = str("morphe_blocklist_search_loading");
        renderList();

        Utils.runOnBackgroundThread(() -> {
            List<ChannelSearchClient.Result> found = ChannelSearchClient.search(query);
            Utils.runOnMainThread(() -> {
                // The user kept typing, or left the screen.
                if (generation != searchGeneration || list == null || tab != TAB_SEARCH) return;

                if (found == null) {
                    results = new ArrayList<>();
                    status = str("morphe_blocklist_search_error");
                    BlocklistLog.event("search_failed", "query_length=" + query.length());
                } else {
                    results = found;
                    status = found.isEmpty() ? str("morphe_blocklist_search_none") : "";
                }
                renderList();
            });
        });
    }

    // endregion

    // region Lists

    private void renderList() {
        if (list == null) return;
        list.removeAllViews();

        switch (tab) {
            case TAB_SEARCH -> renderSearchResults();
            case TAB_BLOCKED -> renderBlockedChannels();
            case TAB_LOG -> renderLog();
            default -> renderWords();
        }
    }

    private void renderSearchResults() {
        if (!status.isEmpty()) list.addView(message(status));

        for (ChannelSearchClient.Result result : results) {
            final boolean alreadyBlocked = BlocklistStore.isBlocked(result.id);

            String line = result.handle;
            if (!result.details.isEmpty()) line += (line.isEmpty() ? "" : " · ") + result.details;
            if (alreadyBlocked) line = str("morphe_blocklist_already_blocked");

            CheckBox box = new CheckBox(context);
            box.setChecked(alreadyBlocked || selectedIds.contains(result.id));
            box.setEnabled(!alreadyBlocked);
            box.setOnCheckedChangeListener((button, checked) -> {
                if (checked) selectedIds.add(result.id);
                else selectedIds.remove(result.id);
                updateToolbarButton();
            });
            list.addView(channelRow(box, result.name, line, result.avatarUrl, null,
                    alreadyBlocked ? null : v -> box.toggle()));
        }
    }

    @Nullable
    private TextView savedCardText;
    @Nullable
    private android.widget.ProgressBar savedCardProgress;
    /** The joke chosen when the card is drawn: it must not change each time a count arrives. */
    private int savedCardJoke = -1;

    /**
     * The card on top of the Blocked tab. The video counts arrive in the background and only this
     * card is updated: the list of channels and their logos are never redrawn by the count.
     */
    private View savedTimeCard() {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setColor(0x223EA6FF);
        background.setCornerRadius(dp(12));
        card.setBackground(background);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(12), dp(4), dp(12), dp(8));
        card.setLayoutParams(params);

        savedCardText = message("");
        savedCardText.setTextColor(foreground);
        card.addView(savedCardText);

        savedCardProgress = new android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        barParams.setMargins(dp(16), 0, dp(16), dp(12));
        card.addView(savedCardProgress, barParams);

        if (savedCardJoke < 0) savedCardJoke = (int) (Math.random() * 4);
        BlocklistVideoCounts.setListener(() -> {
            if (isAdded() && tab == TAB_BLOCKED) updateSavedCard();
        });
        updateSavedCard();
        BlocklistVideoCounts.refresh();
        return card;
    }

    private String durationText(long minutes) {
        long hours = minutes / 60;
        long days = hours / 24;
        return days >= 730
                ? str("morphe_blocklist_saved_years", String.format(Locale.getDefault(), "%,d", days / 365))
                : hours >= 48
                ? str("morphe_blocklist_saved_days", days)
                : str("morphe_blocklist_saved_hours", Math.max(1, hours));
    }

    private void updateSavedCard() {
        TextView text = savedCardText;
        android.widget.ProgressBar bar = savedCardProgress;
        if (text == null || bar == null) return;

        long[] catalogue = BlocklistVideoCounts.total();
        long channelVideos = catalogue[0], counted = catalogue[1];
        int channelCount = (int) catalogue[2];
        long wordVideos = BlocklistLog.savedTime()[2];
        int wordCount = 0;
        for (BlocklistStore.Word word : BlocklistStore.getWords()) if (word.enabled) wordCount++;

        boolean counting = counted < channelCount && BlocklistVideoCounts.isRunning();
        bar.setVisibility(counting ? View.VISIBLE : View.GONE);
        bar.setMax(Math.max(1, channelCount));
        bar.setProgress((int) counted);

        // Channel videos use their real lengths; videos hidden by words count for a typical length.
        long channelMinutes = catalogue[3] / 60;
        long minutes = channelMinutes + wordVideos * 12;
        String duration = durationText(minutes);

        // Each comparison is a unit length in minutes and the text that shows how many of them it makes.
        Object[][] comparisons = {
                {682.0, "morphe_blocklist_saved_lotr"},      // The Lord of the Rings, extended editions
                {1140.0, "morphe_blocklist_saved_tokyo"},    // a flight Paris - Tokyo and back
                {3000.0, "morphe_blocklist_saved_zelda"},    // finishing a big Zelda game
                {480.0, "morphe_blocklist_saved_sleep"},     // a full night of sleep
        };
        Object[] pick = comparisons[savedCardJoke % comparisons.length];
        long times = Math.max(1, Math.round(minutes / (double) pick[0]));

        StringBuilder out = new StringBuilder(str("morphe_blocklist_saved_title", channelCount,
                String.format(Locale.getDefault(), "%,d", channelVideos)));
        if (counting) out.append(' ').append(str("morphe_blocklist_saved_counting", counted, channelCount));
        if (channelVideos > 0) out.append('\n').append(str("morphe_blocklist_saved_length", durationText(channelMinutes)));
        out.append('\n').append(str("morphe_blocklist_saved_words", wordCount,
                String.format(Locale.getDefault(), "%,d", wordVideos)));
        if (channelVideos + wordVideos >= 10) {
            out.append('\n').append(str("morphe_blocklist_saved_total", duration));
            out.append('\n').append(str((String) pick[1], String.format(Locale.getDefault(), "%,d", times)));
        }
        text.setText(out);
    }
    private void renderBlockedChannels() {
        List<BlocklistStore.Channel> channels = BlocklistStore.getChannels();
        if (channels.isEmpty()) {
            list.addView(message(str("morphe_blocklist_blocked_empty")));
            if (BlocklistStore.hasBackup()) {
                Button restore = new Button(context);
                restore.setText(str("morphe_blocklist_restore_button"));
                restore.setOnClickListener(v -> {
                    int restored = BlocklistStore.restoreBackup();
                    Utils.showToastShort(str("morphe_blocklist_restore_done_toast", restored));
                    renderList();
                });
                list.addView(restore);
            }
            return;
        }
        list.addView(savedTimeCard());

        for (BlocklistStore.Channel channel : channels) {
            CheckBox box = new CheckBox(context);
            box.setChecked(channel.enabled);
            box.setOnCheckedChangeListener((button, checked) ->
                    BlocklistStore.setChannelEnabled(channel.id, checked));

            TextView remove = removeButton(() -> {
                BlocklistStore.removeChannel(channel.id);
                renderList();
            });
            list.addView(channelRow(box, channel.name, channel.handle, channel.avatarUrl, remove,
                    v -> box.toggle()));
        }
    }

    /** A row with a label and a switch bound to a setting. */
    private View settingSwitch(String title, app.morphe.extension.shared.settings.BooleanSetting setting) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView label = new TextView(context);
        label.setText(title);
        label.setTextSize(14);
        label.setTextColor(foreground);
        row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch toggle = new Switch(context);
        toggle.setChecked(setting.get());
        toggle.setOnCheckedChangeListener((button, checked) -> setting.save(checked));
        row.addView(toggle);
        return row;
    }

    private void renderWords() {
        list.addView(settingSwitch(str("morphe_blocklist_name_as_word"), Settings.BLOCKLIST_NAME_AS_WORD));
        List<BlocklistStore.Word> words = BlocklistStore.getWords();
        if (words.isEmpty()) {
            list.addView(message(str("morphe_blocklist_words_empty")));
            return;
        }

        for (BlocklistStore.Word word : words) {
            CheckBox box = new CheckBox(context);
            box.setChecked(word.enabled);
            box.setOnCheckedChangeListener((button, checked) ->
                    BlocklistStore.setWordEnabled(word.text, checked));

            TextView remove = removeButton(() -> {
                BlocklistStore.removeWord(word.text);
                renderList();
            });
            list.addView(simpleRow(box, word.text, remove, v -> box.toggle()));
        }
    }

    private void renderLog() {
        list.addView(message(str("morphe_blocklist_log_intro")));
        list.addView(settingSwitch(str("morphe_blocklist_log_detailed"), Settings.BLOCKLIST_LOG_DETAILED));

        TextView summary = new TextView(context);
        summary.setText(BlocklistLog.summary());
        summary.setTypeface(Typeface.MONOSPACE);
        summary.setTextSize(12);
        summary.setTextColor(foreground);
        summary.setPadding(dp(16), dp(8), dp(16), dp(8));
        list.addView(summary);

        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(dp(12), dp(8), dp(12), dp(8));

        Button export = new Button(context);
        export.setText(str("morphe_blocklist_log_export_button"));
        export.setOnClickListener(v -> startLogExport());
        buttons.addView(export, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button clear = new Button(context);
        clear.setText(str("morphe_blocklist_log_clear_button"));
        clear.setOnClickListener(v -> {
            BlocklistLog.clear();
            Utils.showToastShort(str("morphe_blocklist_log_cleared_toast"));
            renderList();
        });
        buttons.addView(clear, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        list.addView(buttons);
    }

    private void startLogExport() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TITLE, "blocklist-journal.txt");
        startActivityForResult(intent, REQUEST_EXPORT_LOG);
    }

    private void addWordFromInput() {
        String text = input.getText().toString();
        if (BlocklistStore.addWord(text)) {
            input.setText("");
            renderList();
        } else {
            Utils.showToastShort(str("morphe_blocklist_word_invalid"));
        }
    }

    // endregion

    // region Row building

    private View channelRow(CheckBox box, String name, String secondLine, String avatarUrl,
                            @Nullable View trailing, @Nullable View.OnClickListener onClick) {
        LinearLayout row = baseRow(onClick);
        row.addView(box);

        ImageView avatar = new ImageView(context);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0x33808080);
        avatar.setBackground(circle);
        avatar.setClipToOutline(true);
        avatar.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(48), dp(48));
        avatarParams.setMarginEnd(dp(12));
        row.addView(avatar, avatarParams);
        AvatarLoader.load(avatar, avatarUrl, name);

        row.addView(textColumn(name, secondLine),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (trailing != null) row.addView(trailing);
        return row;
    }

    private View simpleRow(CheckBox box, String text, @Nullable View trailing,
                           @Nullable View.OnClickListener onClick) {
        LinearLayout row = baseRow(onClick);
        row.addView(box);
        row.addView(textColumn(text, ""),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (trailing != null) row.addView(trailing);
        return row;
    }

    private LinearLayout baseRow(@Nullable View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        if (onClick != null) row.setOnClickListener(onClick);
        return row;
    }

    private View textColumn(String title, String subtitle) {
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = new TextView(context);
        titleView.setText(title);
        titleView.setTextSize(16);
        titleView.setTextColor(foreground);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        column.addView(titleView);

        if (!subtitle.isEmpty()) {
            TextView subtitleView = new TextView(context);
            subtitleView.setText(subtitle);
            subtitleView.setTextSize(13);
            subtitleView.setTextColor(muted);
            subtitleView.setMaxLines(1);
            subtitleView.setEllipsize(TextUtils.TruncateAt.END);
            column.addView(subtitleView);
        }
        return column;
    }

    private TextView removeButton(Runnable action) {
        TextView button = new TextView(context);
        button.setText("✕");
        button.setTextSize(18);
        button.setTextColor(muted);
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setContentDescription(str("morphe_blocklist_remove"));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private TextView message(String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(14);
        view.setTextColor(muted);
        view.setPadding(dp(16), dp(12), dp(16), dp(12));
        return view;
    }

    private int dp(int value) {
        return dp(context, value);
    }

    private static int dp(Context context, int value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    // endregion

    /**
     * Loads channel logos off the main thread: a small pool of threads (a long list must not
     * start dozens of downloads at once), a memory cache, a disk cache so logos come back
     * instantly and survive restarts, a few retries, and a letter in a circle while there is no logo.
     * Only public images are requested, and no account credentials are sent.
     */
    private static final class AvatarLoader {
        private static final int TIMEOUT_MILLISECONDS = 5000;
        private static final int ATTEMPTS = 3;
        private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
        private static final LruCache<String, Bitmap> cache = new LruCache<>(8 * 1024 * 1024) {
            @Override
            protected int sizeOf(String key, Bitmap bitmap) {
                return bitmap.getByteCount();
            }
        };

        static void load(ImageView view, String url, String name) {
            String key = (url == null || url.isEmpty()) ? "name:" + name : url;
            view.setTag(key);
            view.setImageDrawable(new LetterDrawable(name));

            Bitmap cached = cache.get(key);
            if (cached != null) {
                view.setImageBitmap(cached);
                return;
            }

            WeakReference<ImageView> viewRef = new WeakReference<>(view);
            POOL.execute(() -> {
                Bitmap bitmap = fromDisk(key);
                if (bitmap == null) {
                    String address = url;
                    if (address == null || address.isEmpty()) address = findUrlByName(name);
                    if (address != null && address.startsWith("https://")) {
                        for (int attempt = 0; attempt < ATTEMPTS && bitmap == null; attempt++) {
                            bitmap = download(address);
                        }
                    }
                    if (bitmap != null) toDisk(key, bitmap);
                }
                if (bitmap == null) return;

                final Bitmap result = bitmap;
                cache.put(key, result);
                Utils.runOnMainThread(() -> {
                    ImageView target = viewRef.get();
                    // The row may have been reused for another channel.
                    if (target != null && key.equals(target.getTag())) target.setImageBitmap(result);
                });
            });
        }

        /** Channels blocked from the video menu are saved without a logo: look it up by name. */
        @Nullable
        private static String findUrlByName(String name) {
            try {
                for (ChannelSearchClient.Result result : ChannelSearchClient.search(name)) {
                    if (result.name.equalsIgnoreCase(name)) return result.avatarUrl;
                }
            } catch (Exception ex) {
                Logger.printDebug(() -> "Could not look up the logo of " + name, ex);
            }
            return null;
        }

        @Nullable
        private static File diskFile(String key) {
            try {
                File dir = new File(Utils.getContext().getCacheDir(), "blocklist-logos");
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
                return new File(dir, Integer.toHexString(key.hashCode()) + ".png");
            } catch (Exception ex) {
                return null;
            }
        }

        @Nullable
        private static Bitmap fromDisk(String key) {
            File file = diskFile(key);
            return file != null && file.exists() ? BitmapFactory.decodeFile(file.getPath()) : null;
        }

        private static void toDisk(String key, Bitmap bitmap) {
            File file = diskFile(key);
            if (file == null) return;
            try (FileOutputStream out = new FileOutputStream(file)) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
            } catch (Exception ex) {
                Logger.printDebug(() -> "Could not cache a channel logo", ex);
            }
        }

        private static final long MAX_LOGO_BYTES = 1024 * 1024;

        @Nullable
        private static Bitmap download(String url) {
            // Logos come from the lists, which can be imported from a file: only Google's image
            // servers over https are contacted, so a crafted file cannot make the app call elsewhere.
            if (!BlocklistStore.isSafeAvatarUrl(url)) return null;
            try {
                HttpURLConnection connection = Requester.openConnection(url);
                connection.setConnectTimeout(TIMEOUT_MILLISECONDS);
                connection.setReadTimeout(TIMEOUT_MILLISECONDS);
                if (connection.getResponseCode() != Requester.HTTP_STATUS_CODE_SUCCESS) return null;
                try (InputStream stream = connection.getInputStream()) {
                    // Reads at most 1 MB: a logo is a few kilobytes.
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int read;
                    while ((read = stream.read(chunk)) != -1) {
                        out.write(chunk, 0, read);
                        if (out.size() > MAX_LOGO_BYTES) return null;
                    }
                    return BitmapFactory.decodeByteArray(out.toByteArray(), 0, out.size());
                }
            } catch (Exception ex) {
                Logger.printDebug(() -> "Could not load channel logo: " + url, ex);
                return null;
            }
        }
    }

    /** The first letter of the channel in a grey circle, shown until the logo arrives. */
    private static final class LetterDrawable extends Drawable {
        private final String letter;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        LetterDrawable(String name) {
            letter = name == null || name.isBlank() ? "?" : name.strip().substring(0, 1).toUpperCase();
            paint.setColor(0xFF808080);
            paint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            paint.setTextSize(bounds.height() * 0.45f);
            float y = bounds.exactCenterY() - (paint.descent() + paint.ascent()) / 2;
            canvas.drawText(letter, bounds.exactCenterX(), y, paint);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
