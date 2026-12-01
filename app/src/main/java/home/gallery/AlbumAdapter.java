package home.gallery;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

final class AlbumAdapter extends RecyclerView.Adapter<AlbumAdapter.Holder> {
    interface Listener {
        void onAlbum(Album a);
    }

    private final Context context;
    private final Listener listener;
    private List<Album> albums = new ArrayList<>();

    AlbumAdapter(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void setData(List<Album> list) {
        albums = list;
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return albums.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(context, 6);
        col.setPadding(p, p, p, Ui.dp(context, 10));
        col.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        SquareFrame frame = new SquareFrame(context);
        frame.setBackgroundColor(context.getColor(R.color.placeholder));
        float radius = Ui.dp(context, 14);
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        frame.setClipToOutline(true);
        ImageView cover = new ImageView(context);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(cover, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ImageView icon = new ImageView(context);
        int is = Ui.dp(context, 40);
        frame.addView(icon, new FrameLayout.LayoutParams(is, is, Gravity.CENTER));
        col.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView name = new TextView(context);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        name.setTextColor(context.getColor(R.color.text));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setPadding(Ui.dp(context, 2), Ui.dp(context, 6), 0, 0);
        col.addView(name);

        TextView count = new TextView(context);
        count.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        count.setTextColor(context.getColor(R.color.text2));
        count.setPadding(Ui.dp(context, 2), 0, 0, 0);
        col.addView(count);

        TypedValue tv = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        col.setForeground(context.getDrawable(tv.resourceId));

        Holder h = new Holder(col, cover, icon, name, count);
        col.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) listener.onAlbum(albums.get(pos));
        });
        return h;
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int pos) {
        Album a = albums.get(pos);
        h.name.setText(a.name);
        String count = a.count >= 0 ? Ui.count(a.count) : "";
        if (a.showPath && a.relPath != null) count += "  ·  " + a.relPath.replaceAll("/$", "");
        h.count.setText(count);
        h.count.setSingleLine(true);
        h.count.setEllipsize(TextUtils.TruncateAt.START);
        h.count.setVisibility(a.count >= 0 ? View.VISIBLE : View.GONE);
        if (a.cover != null) {
            ThumbLoader.load(h.cover, a.cover, 384);
        } else {
            h.cover.setTag(R.id.thumb_key, null);
            h.cover.setImageDrawable(null);
        }
        if (a.icon != 0) {
            h.icon.setVisibility(View.VISIBLE);
            h.icon.setImageResource(a.icon);
            h.icon.setImageTintList(ColorStateList.valueOf(a.cover != null ? Color.WHITE : context.getColor(R.color.text2)));
            h.icon.setElevation(a.cover != null ? 4 : 0);
        } else {
            h.icon.setVisibility(View.GONE);
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView cover, icon;
        final TextView name, count;

        Holder(View v, ImageView cover, ImageView icon, TextView name, TextView count) {
            super(v);
            this.cover = cover;
            this.icon = icon;
            this.name = name;
            this.count = count;
        }
    }
}
