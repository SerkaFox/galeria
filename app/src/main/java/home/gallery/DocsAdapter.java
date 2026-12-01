package home.gallery;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/** Recent PDFs. Tap opens, long press offers to remove from the list. */
final class DocsAdapter extends RecyclerView.Adapter<DocsAdapter.Holder> {
    interface Listener {
        void onOpen(PdfRecents.Entry e);

        void onLongPress(PdfRecents.Entry e);
    }

    private final Context context;
    private final Listener listener;
    private List<PdfRecents.Entry> items = new ArrayList<>();

    DocsAdapter(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void setData(List<PdfRecents.Entry> list) {
        items = list;
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int p = Ui.dp(context, 16);
        row.setPadding(p, Ui.dp(context, 10), p, Ui.dp(context, 10));
        row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TypedValue tv = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true);
        row.setBackgroundResource(tv.resourceId);
        ImageView icon = new ImageView(context);
        icon.setImageResource(R.drawable.ic_pdf);
        icon.setImageTintList(ColorStateList.valueOf(0xFFD93025));
        row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(context, 32), Ui.dp(context, 32)));
        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(Ui.dp(context, 16), 0, 0, 0);
        TextView name = new TextView(context);
        name.setTextColor(context.getColor(R.color.text));
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        texts.addView(name);
        TextView date = new TextView(context);
        date.setTextColor(context.getColor(R.color.text2));
        date.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        texts.addView(date);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Holder h = new Holder(row, icon, name, date);
        row.setOnClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) listener.onOpen(items.get(pos));
        });
        row.setOnLongClickListener(v -> {
            int pos = h.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) listener.onLongPress(items.get(pos));
            return true;
        });
        return h;
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int pos) {
        PdfRecents.Entry e = items.get(pos);
        h.name.setText(e.name);
        boolean archive = ArchiveActivity.isArchive(e.name);
        boolean text = TextActivity.isText(e.name, null);
        h.icon.setImageResource(archive ? R.drawable.ic_archive : text ? R.drawable.ic_text : R.drawable.ic_pdf);
        h.icon.setImageTintList(ColorStateList.valueOf(archive ? 0xFFB0782B : text ? context.getColor(R.color.accent) : 0xFFD93025));
        h.date.setText("Открыт " + Ui.fullDate(e.time));
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView name, date;
        final ImageView icon;

        Holder(View v, ImageView icon, TextView name, TextView date) {
            super(v);
            this.icon = icon;
            this.name = name;
            this.date = date;
        }
    }
}
