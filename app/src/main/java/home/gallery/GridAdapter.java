package home.gallery;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Date-sectioned grid of thumbnails with multi-select. */
final class GridAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
    interface Listener {
        void onItemClick(int index, int position);

        void onItemLongClick(int position);

        void onSelectionChanged();
    }

    private static final int TYPE_HEADER = 0, TYPE_ITEM = 1;
    private static final Object PAYLOAD_SELECTION = new Object();

    private static final class Header {
        final String title;
        final long id;

        Header(String title, long id) {
            this.title = title;
            this.id = id;
        }
    }

    private final Context context;
    private final Listener listener;
    private final List<Object> rows = new ArrayList<>();
    private int[] indices = new int[0];
    private List<MediaItem> items = Collections.emptyList();
    private final Set<Long> selected = new HashSet<>();
    private Set<Long> dragBase = Collections.emptySet();
    private boolean selecting;
    int thumbSize = 384;

    GridAdapter(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
        setHasStableIds(true);
    }

    void setData(List<MediaItem> list, boolean byDay) {
        items = list;
        rows.clear();
        List<Integer> idx = new ArrayList<>(list.size() + 64);
        int last = Integer.MIN_VALUE;
        for (int i = 0; i < list.size(); i++) {
            MediaItem m = list.get(i);
            int key = byDay ? Ui.dayKey(m.date) : Ui.monthKey(m.date);
            if (key != last) {
                rows.add(new Header(byDay ? Ui.dayTitle(m.date) : Ui.monthTitle(m.date), -1L - key));
                idx.add(-1);
                last = key;
            }
            rows.add(m);
            idx.add(i);
        }
        indices = new int[idx.size()];
        for (int i = 0; i < indices.length; i++) indices[i] = idx.get(i);
        if (!selected.isEmpty()) {
            Set<Long> alive = new HashSet<>();
            for (MediaItem m : list) alive.add(m.id);
            selected.retainAll(alive);
        }
        notifyDataSetChanged();
    }

    boolean isHeader(int pos) {
        return pos >= 0 && pos < rows.size() && rows.get(pos) instanceof Header;
    }

    MediaItem itemAt(int pos) {
        if (pos < 0 || pos >= rows.size()) return null;
        Object o = rows.get(pos);
        return o instanceof MediaItem ? (MediaItem) o : null;
    }

    MediaItem itemAtOrAfter(int pos) {
        for (int p = Math.max(0, pos); p < rows.size(); p++) {
            MediaItem m = itemAt(p);
            if (m != null) return m;
        }
        return null;
    }

    int positionOf(long id) {
        for (int p = 0; p < rows.size(); p++) {
            Object o = rows.get(p);
            if (o instanceof MediaItem && ((MediaItem) o).id == id) return p;
        }
        return -1;
    }

    // --- selection ---

    boolean isSelecting() {
        return selecting;
    }

    int selectedCount() {
        return selected.size();
    }

    boolean isSelected(int pos) {
        MediaItem m = itemAt(pos);
        return m != null && selected.contains(m.id);
    }

    List<MediaItem> selectedItems() {
        List<MediaItem> out = new ArrayList<>();
        for (MediaItem m : items) if (selected.contains(m.id)) out.add(m);
        return out;
    }

    void setSelecting(boolean on) {
        if (selecting == on) return;
        selecting = on;
        if (!on) selected.clear();
        notifyItemRangeChanged(0, rows.size(), PAYLOAD_SELECTION);
    }

    void toggle(int pos) {
        MediaItem m = itemAt(pos);
        if (m == null) return;
        if (!selected.remove(m.id)) selected.add(m.id);
        notifyItemChanged(pos, PAYLOAD_SELECTION);
        int h = headerOf(pos);
        if (h >= 0) notifyItemChanged(h, PAYLOAD_SELECTION);
        listener.onSelectionChanged();
    }

    void selectAll() {
        if (selected.size() == items.size()) {
            selected.clear();
        } else {
            for (MediaItem m : items) selected.add(m.id);
        }
        notifyItemRangeChanged(0, rows.size(), PAYLOAD_SELECTION);
        listener.onSelectionChanged();
    }

    void toggleGroup(int headerPos) {
        int end = groupEnd(headerPos);
        boolean all = groupSelected(headerPos);
        for (int p = headerPos + 1; p < end; p++) {
            MediaItem m = itemAt(p);
            if (m == null) continue;
            if (all) selected.remove(m.id);
            else selected.add(m.id);
        }
        notifyItemRangeChanged(headerPos, end - headerPos, PAYLOAD_SELECTION);
        listener.onSelectionChanged();
    }

    void beginDrag() {
        dragBase = new HashSet<>(selected);
    }

    /** Drag-select: everything between from and to gets `value`, the rest returns to how it was. */
    void dragRange(int from, int to, boolean value) {
        Set<Long> next = new HashSet<>(dragBase);
        for (int p = Math.min(from, to); p <= Math.max(from, to); p++) {
            MediaItem m = itemAt(p);
            if (m == null) continue;
            if (value) next.add(m.id);
            else next.remove(m.id);
        }
        if (next.equals(selected)) return;
        selected.clear();
        selected.addAll(next);
        notifyItemRangeChanged(0, rows.size(), PAYLOAD_SELECTION);
        listener.onSelectionChanged();
    }

    private int headerOf(int pos) {
        for (int p = pos; p >= 0; p--) if (isHeader(p)) return p;
        return -1;
    }

    private int groupEnd(int headerPos) {
        int p = headerPos + 1;
        while (p < rows.size() && !isHeader(p)) p++;
        return p;
    }

    private boolean groupSelected(int headerPos) {
        int end = groupEnd(headerPos);
        for (int p = headerPos + 1; p < end; p++) {
            MediaItem m = itemAt(p);
            if (m != null && !selected.contains(m.id)) return false;
        }
        return true;
    }

    // --- adapter ---

    @Override
    public int getItemCount() {
        return rows.size();
    }

    @Override
    public int getItemViewType(int pos) {
        return isHeader(pos) ? TYPE_HEADER : TYPE_ITEM;
    }

    @Override
    public long getItemId(int pos) {
        Object o = rows.get(pos);
        return o instanceof Header ? ((Header) o).id : ((MediaItem) o).id;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return type == TYPE_HEADER ? createHeader() : createCell();
    }

    private HeaderHolder createHeader() {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(context, 14), Ui.dp(context, 18), Ui.dp(context, 10), Ui.dp(context, 8));
        row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = new TextView(context);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTextColor(context.getColor(R.color.text));
        title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        ImageView check = new ImageView(context);
        int s = Ui.dp(context, 24);
        row.addView(check, new LinearLayout.LayoutParams(s, s));
        HeaderHolder h = new HeaderHolder(row, title, check);
        row.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && selecting) toggleGroup(pos);
        });
        row.setOnLongClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) return false;
            listener.onItemLongClick(pos);
            return true;
        });
        return h;
    }

    private CellHolder createCell() {
        SquareFrame frame = new SquareFrame(context);
        int pad = Ui.dp(context, 1);
        frame.setPadding(pad, pad, pad, pad);
        frame.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(context.getColor(R.color.placeholder));
        frame.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        int m = Ui.dp(context, 6);
        TextView badge = new TextView(context);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        badge.setTextColor(Color.WHITE);
        badge.setShadowLayer(4, 0, 1, 0xB0000000);
        badge.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        badge.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_play, 0, 0, 0);
        badge.setCompoundDrawableTintList(ColorStateList.valueOf(Color.WHITE));
        badge.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        bl.setMargins(m, m, m, m / 2);
        frame.addView(badge, bl);

        ImageView fav = new ImageView(context);
        fav.setImageResource(R.drawable.ic_favorite);
        fav.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        fav.setElevation(2);
        int fs = Ui.dp(context, 16);
        FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(fs, fs, Gravity.BOTTOM | Gravity.START);
        fl.setMargins(m, m, m, m);
        frame.addView(fav, fl);

        ImageView check = new ImageView(context);
        int cs = Ui.dp(context, 24);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(cs, cs, Gravity.TOP | Gravity.START);
        cl.setMargins(m, m, m, m);
        frame.addView(check, cl);

        CellHolder h = new CellHolder(frame, image, badge, fav, check);
        frame.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) return;
            if (selecting) toggle(pos);
            else listener.onItemClick(indices[pos], pos);
        });
        frame.setOnLongClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos == RecyclerView.NO_POSITION) return false;
            listener.onItemLongClick(pos);
            return true;
        });
        return h;
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int pos, @NonNull List<Object> payloads) {
        if (payloads.isEmpty()) onBindViewHolder(holder, pos);
        else bindSelection(holder, pos);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int pos) {
        if (holder instanceof HeaderHolder) {
            ((HeaderHolder) holder).title.setText(((Header) rows.get(pos)).title);
        } else {
            CellHolder h = (CellHolder) holder;
            MediaItem m = (MediaItem) rows.get(pos);
            ThumbLoader.load(h.image, m, thumbSize);
            if (m.video) {
                h.badge.setVisibility(View.VISIBLE);
                h.badge.setText(m.duration > 0 ? Ui.duration(m.duration) : "");
            } else {
                h.badge.setVisibility(View.GONE);
            }
            h.fav.setVisibility(m.favorite ? View.VISIBLE : View.GONE);
            h.itemView.setContentDescription((m.video ? "Видео " : "Фото ") + m.name);
        }
        bindSelection(holder, pos);
    }

    private void bindSelection(RecyclerView.ViewHolder holder, int pos) {
        int accent = context.getColor(R.color.accent);
        if (holder instanceof HeaderHolder) {
            HeaderHolder h = (HeaderHolder) holder;
            h.check.setVisibility(selecting ? View.VISIBLE : View.GONE);
            if (selecting) {
                boolean all = groupSelected(pos);
                h.check.setImageResource(all ? R.drawable.ic_check_circle : R.drawable.ic_circle);
                h.check.setImageTintList(ColorStateList.valueOf(all ? accent : context.getColor(R.color.text2)));
            }
            return;
        }
        CellHolder h = (CellHolder) holder;
        MediaItem m = (MediaItem) rows.get(pos);
        boolean sel = selected.contains(m.id);
        h.check.setVisibility(selecting ? View.VISIBLE : View.GONE);
        h.check.setImageResource(sel ? R.drawable.ic_check_circle : R.drawable.ic_circle);
        h.check.setImageTintList(ColorStateList.valueOf(sel ? accent : Color.WHITE));
        h.check.setBackgroundResource(sel ? R.drawable.check_bg : 0);
        float scale = sel ? 0.84f : 1f;
        if (h.image.getScaleX() != scale) h.image.animate().scaleX(scale).scaleY(scale).setDuration(120).start();
        h.itemView.setBackgroundColor(sel ? context.getColor(R.color.selected_bg) : Color.TRANSPARENT);
    }

    static final class HeaderHolder extends RecyclerView.ViewHolder {
        final TextView title;
        final ImageView check;

        HeaderHolder(View v, TextView title, ImageView check) {
            super(v);
            this.title = title;
            this.check = check;
        }
    }

    static final class CellHolder extends RecyclerView.ViewHolder {
        final ImageView image, fav, check;
        final TextView badge;

        CellHolder(View v, ImageView image, TextView badge, ImageView fav, ImageView check) {
            super(v);
            this.image = image;
            this.badge = badge;
            this.fav = fav;
            this.check = check;
        }
    }
}
