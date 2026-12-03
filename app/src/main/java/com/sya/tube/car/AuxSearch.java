package com.sya.tube.car;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.sya.tube.legacy.SearchController;
import com.sya.tube.legacy.SearchItem;
import com.sya.tube.legacy.SearchSuggestions;
import com.thekirankumar.youtubeauto2.R;
import com.thekirankumar.youtubeauto2.utils.CarEditText;
import java.util.List;

/**
 * Aux's own search screen on the car. Android Auto only supplies its keyboard, the search field and the suggestions
 * above it are drawn by Aux in Aux's colors instead of Android Auto's search page
 */
public final class AuxSearch {
    public interface Host {
        void onSearch(String query);
        void onSearchClosed();
        /** Searches made before, newest first, shown while the field is empty */
        default List<String> recentSearches() { return java.util.Collections.emptyList(); }
        /** Listens for a spoken search, false when voice can't be used here */
        default boolean listen(java.util.function.Consumer<String> heard, Runnable stopped) { return false; }
        default void stopListening() {}
    }

    private static final int MAX_ROWS = 5;
    private final FrameLayout parent;
    private final SearchController input;
    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SearchSuggestions suggestions = new SearchSuggestions();
    private View root;
    private CarEditText field;
    private ImageButton clear;
    private LinearLayout rows;
    private TextView empty;
    private String suggestBase;
    private long generation;
    private Runnable pending;
    private boolean typing, listening;
    private ImageButton mic;
    private String hint;

    public AuxSearch(FrameLayout parent, SearchController input, Host host) {
        this.parent = parent;
        this.input = input;
        this.host = host;
    }

    public boolean isShown() { return root != null && root.getParent() != null; }

    /** suggestBase is the autocomplete address for the service being searched, null when it has none */
    public void show(String hint, String emptyText, String suggestBase) {
        this.suggestBase = suggestBase;
        if (root == null) build();
        this.hint = hint;
        setListening(false);
        field.setHint(hint);
        field.setText("");
        empty.setText(emptyText);
        showItems(java.util.Collections.emptyList());
        if (root.getParent() == null) parent.addView(root, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.bringToFront();
        startTyping();
    }

    public void hide() {
        if (root == null || root.getParent() == null) return;
        generation++;
        suggestions.cancel();
        if (pending != null) handler.removeCallbacks(pending);
        if (listening) host.stopListening();
        setListening(false);
        stopTyping();
        parent.removeView(root);
        host.onSearchClosed();
    }

    private void startTyping() {
        field.requestFocus();
        input.startInput(field);
        typing = true;
    }

    private void stopTyping() {
        if (!typing) return;
        typing = false;
        input.stopInput();
    }

    private void submit(String query) {
        String text = query == null ? "" : query.trim();
        if (text.isEmpty()) return;
        hide();
        host.onSearch(text);
    }

    private void build() {
        Context c = parent.getContext();
        LinearLayout column = new LinearLayout(c);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(c.getColor(R.color.tube_background));
        column.setClickable(true);
        column.setPadding(CarStyle.dp(c, 20), CarStyle.dp(c, 14), CarStyle.dp(c, 20), CarStyle.dp(c, 14));

        LinearLayout bar = new LinearLayout(c);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        ImageButton close = iconButton(c, R.drawable.tube_ic_close, "Close search");
        close.setOnClickListener(v -> hide());
        bar.addView(close, new LinearLayout.LayoutParams(CarStyle.dp(c, 60), CarStyle.dp(c, 60)));

        LinearLayout pill = new LinearLayout(c);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(CarStyle.rounded(c.getColor(R.color.tube_surface), CarStyle.dp(c, 30)));
        pill.setPadding(CarStyle.dp(c, 20), 0, CarStyle.dp(c, 8), 0);
        ImageView glass = new ImageView(c);
        glass.setImageResource(R.drawable.tube_ic_search);
        glass.setImageTintList(android.content.res.ColorStateList.valueOf(c.getColor(R.color.tube_muted)));
        pill.addView(glass, new LinearLayout.LayoutParams(CarStyle.dp(c, 26), CarStyle.dp(c, 26)));

        field = new CarEditText(c, null);
        field.setBackground(null);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        field.setTextColor(c.getColor(R.color.tube_on_surface));
        field.setHintTextColor(c.getColor(R.color.tube_muted));
        field.setShowSoftInputOnFocus(false);
        field.setPadding(CarStyle.dp(c, 14), 0, CarStyle.dp(c, 8), 0);
        field.setOnClickListener(v -> startTyping());
        field.setOnEditorActionListener((v, action, event) -> {
            boolean enter = event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_UP;
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE || action == EditorInfo.IME_ACTION_GO || enter) {
                submit(String.valueOf(field.getText()));
                return true;
            }
            return false;
        });
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { textChanged(String.valueOf(s)); }
        });
        pill.addView(field, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));

        clear = iconButton(c, R.drawable.tube_ic_close, "Clear");
        clear.setPadding(CarStyle.dp(c, 12), CarStyle.dp(c, 12), CarStyle.dp(c, 12), CarStyle.dp(c, 12));
        clear.setVisibility(View.GONE);
        clear.setOnClickListener(v -> { field.setText(""); startTyping(); });
        pill.addView(clear, new LinearLayout.LayoutParams(CarStyle.dp(c, 48), CarStyle.dp(c, 48)));

        mic = iconButton(c, R.drawable.tube_ic_mic, "Search by voice");
        mic.setPadding(CarStyle.dp(c, 11), CarStyle.dp(c, 11), CarStyle.dp(c, 11), CarStyle.dp(c, 11));
        mic.setOnClickListener(v -> toggleVoice());
        pill.addView(mic, new LinearLayout.LayoutParams(CarStyle.dp(c, 48), CarStyle.dp(c, 48)));

        LinearLayout.LayoutParams pillSize = new LinearLayout.LayoutParams(0, CarStyle.dp(c, 60), 1);
        pillSize.setMarginStart(CarStyle.dp(c, 10));
        bar.addView(pill, pillSize);
        column.addView(bar);

        rows = new LinearLayout(c);
        rows.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rowsSize = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowsSize.topMargin = CarStyle.dp(c, 10);
        rowsSize.setMarginStart(CarStyle.dp(c, 70));
        column.addView(rows, rowsSize);

        empty = CarStyle.text(c, "", 18, false);
        LinearLayout.LayoutParams emptySize = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        emptySize.topMargin = CarStyle.dp(c, 18);
        emptySize.setMarginStart(CarStyle.dp(c, 90));
        column.addView(empty, emptySize);
        root = column;
    }

    private static ImageButton iconButton(Context c, int icon, String label) {
        ImageButton button = new ImageButton(c);
        button.setImageResource(icon);
        button.setContentDescription(label);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setPadding(CarStyle.dp(c, 16), CarStyle.dp(c, 16), CarStyle.dp(c, 16), CarStyle.dp(c, 16));
        button.setImageTintList(android.content.res.ColorStateList.valueOf(c.getColor(R.color.tube_on_surface)));
        button.setBackground(rowBackground(c, CarStyle.dp(c, 30)));
        return button;
    }

    private static StateListDrawable rowBackground(Context c, float radius) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, CarStyle.rounded(c.getColor(R.color.tube_surface_high), radius));
        android.graphics.drawable.GradientDrawable focused = CarStyle.rounded(Color.TRANSPARENT, radius);
        focused.setStroke(CarStyle.dp(c, 3), Color.WHITE);
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[]{}, CarStyle.rounded(Color.TRANSPARENT, radius));
        return states;
    }

    /** The mic turns white while listening, what was heard fills the field and searches at once */
    private void toggleVoice() {
        if (listening) { host.stopListening(); setListening(false); return; }
        stopTyping();
        boolean started = host.listen(heard -> {
            setListening(false);
            if (heard == null || heard.trim().isEmpty()) { startTyping(); return; }
            field.setText(heard);
            submit(heard);
        }, () -> { setListening(false); startTyping(); });
        if (started) setListening(true); else startTyping();
    }

    private void setListening(boolean on) {
        listening = on;
        if (mic == null) return;
        Context c = parent.getContext();
        mic.setBackground(on ? CarStyle.rounded(c.getColor(R.color.tube_on_surface), CarStyle.dp(c, 24)) : rowBackground(c, CarStyle.dp(c, 24)));
        mic.setImageTintList(android.content.res.ColorStateList.valueOf(on ? c.getColor(R.color.tube_background) : c.getColor(R.color.tube_on_surface)));
        field.setHint(on ? "Listening" : hint);
    }

    private void textChanged(String text) {
        clear.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        if (pending != null) handler.removeCallbacks(pending);
        suggestions.cancel();
        long id = ++generation;
        if (text.trim().isEmpty()) { showItems(java.util.Collections.emptyList()); return; }
        // The typed words always come first, suggestions fill in below them as they arrive
        showItems(java.util.Collections.emptyList());
        if (suggestBase == null) return;
        pending = () -> suggestions.load(suggestBase, text, items -> handler.post(() -> { if (id == generation && isShown()) showItems(items); }));
        handler.postDelayed(pending, 250);
    }

    private void showItems(List<SearchItem> items) {
        Context c = parent.getContext();
        rows.removeAllViews();
        String typed = field == null ? "" : String.valueOf(field.getText()).trim();
        if (typed.isEmpty()) {
            List<String> recent = host.recentSearches();
            empty.setVisibility(recent.isEmpty() ? View.VISIBLE : View.GONE);
            for (int i = 0; i < recent.size() && i < MAX_ROWS; i++) rows.addView(row(c, recent.get(i), false, R.drawable.tube_ic_history));
            return;
        }
        empty.setVisibility(View.GONE);
        rows.addView(row(c, typed, true));
        int shown = 1;
        for (SearchItem item : items) {
            String title = String.valueOf(item.getTitle());
            if (shown >= MAX_ROWS) break;
            if (title.equalsIgnoreCase(typed)) continue;
            rows.addView(row(c, title, false));
            shown++;
        }
    }

    private View row(Context c, String title, boolean typed) { return row(c, title, typed, R.drawable.tube_ic_search); }

    private View row(Context c, String title, boolean typed, int iconRes) {
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setBackground(rowBackground(c, CarStyle.dp(c, 16)));
        row.setPadding(CarStyle.dp(c, 20), 0, CarStyle.dp(c, 20), 0);
        ImageView icon = new ImageView(c);
        icon.setImageResource(iconRes);
        icon.setImageTintList(android.content.res.ColorStateList.valueOf(c.getColor(typed ? R.color.tube_on_surface : R.color.tube_muted)));
        row.addView(icon, new LinearLayout.LayoutParams(CarStyle.dp(c, 24), CarStyle.dp(c, 24)));
        TextView text = CarStyle.text(c, title, 20, typed);
        if (!typed) text.setTextColor(c.getColor(R.color.tube_on_surface));
        text.setTypeface(typed ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        text.setSingleLine(true);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        text.setPadding(CarStyle.dp(c, 20), 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.setOnClickListener(v -> submit(title));
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, CarStyle.dp(c, 60)));
        return row;
    }
}
