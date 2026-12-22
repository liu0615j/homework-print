package com.liu0615j.homeworkprint;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.print.PrintManager;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_PICK = 1;
    private static final int REQ_SAVE_PDF = 2;
    private static final int[] MARGINS = {24, 48, 80};
    private static final long MAX_FILE = 80L * 1024 * 1024;
    /** List preview width: big enough to read on a phone, still light
     *  enough to hold every page. Full-screen renders one page at
     *  PAGE_W (150dpi, print enhancement on) so it matches the print. */
    private static final int PREVIEW_W = 800;

    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private final List<Doc> docs = new ArrayList<>();
    private List<PageRef> pages = new ArrayList<>();
    private final List<Bitmap> previews = new ArrayList<>();
    private volatile int renderToken = 0;
    private String fileSummary = "";

    private TextView status;
    private LinearLayout previewBox;
    private EditText headerInput;
    private Spinner marginSpinner;
    private Button[] colBtns, rowBtns, fontBtns;
    private int selFont = FontScale.NORMAL;
    private int selCols = 0, selRows = 0; // 0 = 自动
    /** True after the user picks a font size with a PPTX loaded:
     *  slides then use FontScale.slideGridFor （大 1列3行 / 特大
     *  一页一张） so glyphs get obviously bigger. Tapping 左右/上下
     *  or 恢复自动 turns it off (manual grid wins). */
    private boolean slideFontGrid;
    private String gridDesc = "";
    private SeekBar overlapBar;
    private TextView overlapLabel;
    private CheckBox bwCheck;
    private CheckBox skipCoverCheck;
    private Button printBtn, pdfBtn, pickBtn, restoreDeletedBtn, previewBtn;
    private LinearLayout settingsBox;
    private boolean renderPending;
    private boolean printJobActive; // one system print job at a time
    private boolean previewAfterRender;
    private FrameLayout rootView;
    /** Manual drag placements per sheet: key doc+unitIndex+grid -> rects
     *  as page fractions. Cleared on grid change / restore auto / new file. */
    private final java.util.Map<String, double[][]> manualStore =
            new java.util.HashMap<>();
    private final List<Object[]> deletedStack = new ArrayList<>(); // {index, PageRef, Bitmap}

    /** One loaded file, already parsed into a renderable model. */
    static final class Doc {
        String name;
        FormatDetect.Kind kind;
        Bitmap image;                 // IMAGE
        float[] ink;                  // IMAGE
        boolean sampled;
        PptxParser.Deck deck;         // PPTX
        List<DocModel.Block> blocks;  // DOCX/XLSX/TXT
        Uri pdfUri;                   // PDF (reopened per render)
        int pdfPages;
        double pdfAspect = 0.707; // first page width/height
        // per-render caches, rebuilt when settings change
        List<int[]> slices;
        List<List<FlowLayout.Placed>> flowPages;
    }

    static final class PageRef {
        final Doc doc;
        final int index; // slice idx / pdf page / first slide idx / flow page idx
        final int cols, rows; // grid on this A4 sheet (1x1 for flow docs)
        double[][] manual; // drag placements (page fractions) or null = auto
        PageRef(Doc doc, int index) { this(doc, index, 1, 1); }
        PageRef(Doc doc, int index, int cols, int rows) {
            this.doc = doc; this.index = index; this.cols = cols; this.rows = rows;
        }
    }

    static final class Settings {
        double scale, overlap;
        int margin, cols, rows; // cols/rows 0 = 自动
        int fontIdx = FontScale.NORMAL;
        boolean slideFontGrid;
        boolean skipFirst;
        boolean bw;
        String header;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(buildUi());
        handleIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** Files arriving from WeChat share / "open with" / other apps. */
    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (action == null) return;
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (list != null) uris.addAll(list);
        } else if (Intent.ACTION_VIEW.equals(action)) {
            if (intent.getData() != null) uris.add(intent.getData());
        }
        if (uris.isEmpty() && intent.getClipData() != null
                && (Intent.ACTION_SEND.equals(action)
                || Intent.ACTION_SEND_MULTIPLE.equals(action))) {
            ClipData clip = intent.getClipData();
            for (int i = 0; i < clip.getItemCount(); i++)
                if (clip.getItemAt(i).getUri() != null)
                    uris.add(clip.getItemAt(i).getUri());
        }
        if (!uris.isEmpty()) {
            loadFiles(uris);
            return;
        }
        if (Intent.ACTION_SEND.equals(action)) {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null && !text.trim().isEmpty()) {
                Doc doc = new Doc();
                doc.name = "分享的文字";
                doc.kind = FormatDetect.Kind.TXT;
                doc.blocks = OfficeParsers.textToBlocks(text);
                docs.clear();
                manualStore.clear();
                slideFontGrid = false;
                docs.add(doc);
                fileSummary = doc.name + "（文本）";
                render();
            }
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private View buildUi() {
        rootView = new FrameLayout(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(246, 247, 249));

        TextView title = new TextView(this);
        title.setText("📄 作业打印助手  v3.4");
        title.setTextSize(22);
        title.setTextColor(Color.BLACK);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(14), 0, dp(2));
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("选文件 → 看预览（点图可放大）→ 打印，自动排好不用调");
        sub.setTextSize(14);
        sub.setTextColor(Color.DKGRAY);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, 0, 0, dp(8));
        root.addView(sub);

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(dp(14), 0, dp(14), dp(6));

        pickBtn = bigButton("📂  选作业文件（图片/PDF/PPT/Word/Excel）");
        pickBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickFiles(); }
        });
        controls.addView(pickBtn);

        settingsBox = new LinearLayout(this);
        settingsBox.setOrientation(LinearLayout.VERTICAL);
        settingsBox.setVisibility(View.GONE);
        Button adjustBtn = bigButton("⚙️ 调整排版（不用调也能打）");
        adjustBtn.setTextSize(15);
        adjustBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                settingsBox.setVisibility(settingsBox.getVisibility() == View.VISIBLE
                        ? View.GONE : View.VISIBLE);
            }
        });
        controls.addView(adjustBtn);
        controls.addView(settingsBox);

        settingsBox.addView(fontRow());

        skipCoverCheck = new CheckBox(this);
        skipCoverCheck.setText("不打第一张（封面）");
        skipCoverCheck.setChecked(false);
        skipCoverCheck.setTextSize(16);
        skipCoverCheck.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(android.widget.CompoundButton b, boolean c) {
                        render();
                    }
                });
        settingsBox.addView(skipCoverCheck);

        headerInput = new EditText(this);
        headerInput.setHint("姓名班级（可不填，印在每页最上面）");
        headerInput.setTextSize(16);
        headerInput.setSingleLine(true);
        headerInput.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {}
            public void afterTextChanged(Editable s) { render(); }
        });
        settingsBox.addView(headerInput);

        LinearLayout row1 = hRow();
        row1.addView(label("边距 "));
        marginSpinner = spinner(new String[]{"窄", "正常", "宽"}, 1);
        row1.addView(marginSpinner);
        bwCheck = new CheckBox(this);
        bwCheck.setText("黑白打印");
        bwCheck.setChecked(false);
        bwCheck.setTextSize(15);
        bwCheck.setOnCheckedChangeListener(
                new android.widget.CompoundButton.OnCheckedChangeListener() {
                    public void onCheckedChanged(android.widget.CompoundButton b, boolean c) {
                        render();
                    }
                });
        row1.addView(bwCheck);
        settingsBox.addView(row1);

        settingsBox.addView(gridRow("左右放：", true));
        settingsBox.addView(gridRow("上下放：", false));

        LinearLayout row2 = hRow();
        row2.addView(label("长图重叠 "));
        overlapBar = new SeekBar(this);
        overlapBar.setMax(10);
        overlapBar.setProgress(3);
        overlapBar.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        overlapBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                overlapLabel.setText(p + "%");
                if (fromUser) render();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        row2.addView(overlapBar);
        overlapLabel = label("3%");
        row2.addView(overlapLabel);
        settingsBox.addView(row2);
        Button autoBtn = bigButton("↩️ 恢复自动排版");
        autoBtn.setTextSize(15);
        autoBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                manualStore.clear();
                slideFontGrid = false;
                selFont = FontScale.NORMAL;
                marginSpinner.setSelection(1);
                selCols = 0;
                selRows = 0;
                updateChoiceButtons();
                overlapBar.setProgress(3);
                overlapLabel.setText("3%");
                bwCheck.setChecked(false);
                skipCoverCheck.setChecked(false);
                render();
            }
        });
        settingsBox.addView(autoBtn);
        Button settingsPreviewBtn = bigButton("🔍 看预览效果");
        stylePreviewButton(settingsPreviewBtn);
        settingsPreviewBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showPreviewEffect(); }
        });
        settingsBox.addView(settingsPreviewBtn);

        status = new TextView(this);
        status.setText("第一步：点上面选老师发的文件；微信里点开文件→右上角…→用其他应用打开→作业打印助手也行。");
        status.setTextSize(15);
        status.setTextColor(Color.rgb(37, 99, 235));
        status.setPadding(0, dp(4), 0, dp(2));
        controls.addView(status);
        restoreDeletedBtn = bigButton("↩️ 恢复删掉的页");
        restoreDeletedBtn.setTextSize(15);
        restoreDeletedBtn.setVisibility(View.GONE);
        restoreDeletedBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { restoreDeleted(); }
        });
        controls.addView(restoreDeletedBtn);
        previewBtn = bigButton("🔍 全屏预览");
        stylePreviewButton(previewBtn);
        previewBtn.setEnabled(false);
        previewBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showPreviewEffect(); }
        });
        controls.addView(previewBtn);

        // ONE scroll area for controls + previews, bottom print bar
        // fixed. Controls used to sit outside the ScrollView: expanding
        // 调整排版 made them taller than the screen, squeezed the preview
        // ScrollView to nothing and left the page unscrollable (tai:
        // 设置好滚不动). Now the whole page scrolls as one.
        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(controls);
        previewBox = new LinearLayout(this);
        previewBox.setOrientation(LinearLayout.VERTICAL);
        previewBox.setPadding(dp(14), dp(6), dp(14), dp(14));
        content.addView(previewBox);
        scroll.addView(content);
        root.addView(scroll);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setPadding(dp(14), dp(8), dp(14), dp(14));
        bottom.setBackgroundColor(Color.WHITE);
        printBtn = bigButton("🖨️ 打印");
        printBtn.setEnabled(false);
        printBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { choosePrintScope(0); }
        });
        pdfBtn = bigButton("⬇️ 存成 PDF");
        pdfBtn.setEnabled(false);
        pdfBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startSavePdf(); }
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half.rightMargin = dp(6);
        printBtn.setLayoutParams(half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        half2.leftMargin = dp(6);
        pdfBtn.setLayoutParams(half2);
        bottom.addView(printBtn);
        bottom.addView(pdfBtn);
        root.addView(bottom);
        rootView.addView(root);
        return rootView;
    }

    private Button bigButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(18);
        b.setPadding(dp(10), dp(12), dp(10), dp(12));
        return b;
    }

    /** Preview buttons stand out (solid blue) so they are findable
     *  right after changing a setting, without scrolling to a page. */
    private void stylePreviewButton(Button b) {
        b.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(Color.rgb(37, 99, 235));
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        b.setLayoutParams(lp);
    }

    /** 设置好直接看效果：收起设置区，打开全屏预览第一页。
     *  If a settings change is still re-rendering, wait for that render
     *  to finish first so the preview shows the new setting, not the
     *  stale pages (which are about to be recycled). */
    private void showPreviewEffect() {
        int action = PreviewMath.previewAction(!docs.isEmpty(),
                renderPending, previews.size());
        if (action == PreviewMath.PREVIEW_NONE) {
            status.setText("先点上面「选作业文件」选老师发的文件，排好就能预览。");
            toast("先选作业文件");
            return;
        }
        if (settingsBox != null) settingsBox.setVisibility(View.GONE);
        if (action == PreviewMath.PREVIEW_WAIT) {
            previewAfterRender = true;
            status.setText("正在按新设置排版，排好马上打开预览…");
            return;
        }
        openPreview(0);
    }

    private LinearLayout hRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(4), 0, dp(4));
        return r;
    }

    private TextView label(String t) {
        TextView tv = new TextView(this);
        tv.setText(t);
        tv.setTextSize(15);
        tv.setTextColor(Color.BLACK);
        return tv;
    }

    private Spinner spinner(String[] items, int sel) {
        Spinner sp = new Spinner(this);
        sp.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, items));
        sp.setSelection(sel);
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { render(); }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        return sp;
    }

    /** Font size as one row of big buttons at the top of 调整排版：
     *  字大小：小 正常 大 特大， button text grows with the level so a
     *  student can see what each choice means. Selected = light + ✓. */
    private LinearLayout fontRow() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(label("字大小："));
        LinearLayout row = hRow();
        fontBtns = new Button[FontScale.LABELS.length];
        for (int i = 0; i < fontBtns.length; i++) {
            final int value = i;
            Button b = new Button(this);
            b.setTextSize(13 + i * 3); // 小13 正常16 大19 特大22
            b.setSingleLine(true);
            b.setPadding(dp(2), dp(8), dp(2), dp(8));
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    selFont = value;
                    // slides: fewer per sheet is what makes the
                    // glyphs obviously bigger (in-box growth alone
                    // was ~1.1x, tai: 变化不明显）— but only when
                    // the grid is still 自动. A manually chosen
                    // 2列 must stay 2列 when 大 is tapped next.
                    slideFontGrid = FontScale.shouldUseSlideGrid(
                            hasPptx(), selCols, selRows);
                    if (slideFontGrid) manualStore.clear();
                    updateChoiceButtons();
                    render();
                }
            });
            fontBtns[i] = b;
            row.addView(b);
        }
        box.addView(row);
        TextView hint = label("没手动选左右/上下时，课件选「大」一页放3张、「特大」一页放1张；手动选了列/行，选字大小不会再自动改。");
        hint.setTextSize(13);
        hint.setTextColor(Color.GRAY);
        box.addView(hint);
        updateChoiceButtons();
        return box;
    }

    private boolean hasPptx() {
        for (Doc d : docs)
            if (d.kind == FormatDetect.Kind.PPTX) return true;
        return false;
    }

    /** Selector: 自动 + 1..6列 (or 1..12行) wrapped 7 per line,
     *  selected = light + ✓. Title on its own line so buttons stay tappable. */
    private LinearLayout gridRow(String title, final boolean isCols) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(label(title));
        LinearLayout row = null;
        int max = isCols ? GridLayout.MAX_COLS : GridLayout.MAX_ROWS;
        Button[] btns = new Button[max + 1];
        for (int i = 0; i <= max; i++) {
            if (i % 7 == 0) {
                row = hRow();
                box.addView(row);
            }
            final int value = i;
            Button b = new Button(this);
            b.setTextSize(13);
            b.setSingleLine(true);
            b.setPadding(dp(2), dp(6), dp(2), dp(6));
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    // changing the grid re-lays out every sheet: drop drags;
                    // a manual grid also overrides the font-size grid
                    slideFontGrid = false;
                    if ((isCols ? selCols : selRows) != value) manualStore.clear();
                    if (isCols) selCols = value; else selRows = value;
                    updateChoiceButtons();
                    render();
                }
            });
            btns[i] = b;
            row.addView(b);
        }
        // pad the last line so buttons keep the same width as the line above
        int rem = (max + 1) % 7;
        if (rem != 0 && row != null) {
            for (int i = rem; i < 7; i++) {
                View pad = new View(this);
                pad.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                row.addView(pad);
            }
        }
        if (isCols) colBtns = btns; else rowBtns = btns;
        updateChoiceButtons();
        return box;
    }

    private void updateChoiceButtons() {
        styleChoice(colBtns, selCols, "列");
        styleChoice(rowBtns, selRows, "行");
        if (fontBtns != null) {
            for (int i = 0; i < fontBtns.length; i++) {
                boolean on = i == selFont;
                fontBtns[i].setText((on ? "✓" : "") + FontScale.LABELS[i]);
                fontBtns[i].setTextColor(on ? Color.rgb(29, 78, 216) : Color.DKGRAY);
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(dp(8));
                bg.setColor(on ? Color.rgb(219, 234, 254) : Color.WHITE);
                bg.setStroke(dp(1), on ? Color.rgb(37, 99, 235)
                        : Color.rgb(203, 213, 225));
                fontBtns[i].setBackground(bg);
            }
        }
    }

    private void styleChoice(Button[] btns, int sel, String unit) {
        if (btns == null) return;
        for (int i = 0; i < btns.length; i++) {
            boolean on = i == sel;
            btns[i].setText((on ? "✓" : "") + (i == 0 ? "自动" : i + unit));
            btns[i].setTextColor(on ? Color.rgb(29, 78, 216) : Color.DKGRAY);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(8));
            bg.setColor(on ? Color.rgb(219, 234, 254) : Color.WHITE);
            bg.setStroke(dp(1), on ? Color.rgb(37, 99, 235) : Color.rgb(203, 213, 225));
            btns[i].setBackground(bg);
        }
    }

    private Settings settings() {
        Settings s = new Settings();
        s.scale = FontScale.scaleFor(selFont);
        s.fontIdx = selFont;
        s.slideFontGrid = slideFontGrid;
        s.margin = MARGINS[marginSpinner.getSelectedItemPosition()];
        s.overlap = overlapBar.getProgress() / 100.0;
        s.bw = bwCheck.isChecked();
        s.skipFirst = skipCoverCheck.isChecked();
        s.header = headerInput.getText().toString().trim();
        s.cols = selCols;
        s.rows = selRows;
        return s;
    }

    private void pickFiles() {
        Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("*/*");
        it.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(it, REQ_PICK);
        } catch (Exception e) {
            toast("打不开选文件，请在微信里点开文件→右上角…→用其他应用打开→作业打印助手。");
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_PICK) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++)
                    uris.add(data.getClipData().getItemAt(i).getUri());
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) loadFiles(uris);
        } else if (req == REQ_SAVE_PDF && data.getData() != null) {
            writePdf(data.getData());
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cur = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String name = cur.getString(0);
                if (name != null && !name.isEmpty()) return name;
            }
        } catch (Exception ignored) { }
        String seg = uri.getLastPathSegment();
        return seg != null ? seg : "作业文件";
    }

    private void loadFiles(final List<Uri> uris) {
        status.setText("正在打开文件，自动排版中…");
        setBusy(true);
        bg.execute(new Runnable() { public void run() {
            List<Doc> loaded = new ArrayList<>();
            List<String> notes = new ArrayList<>();
            for (Uri uri : uris) {
                String name = displayName(uri);
                try {
                    loaded.add(loadOne(uri, name));
                } catch (OutOfMemoryError oom) {
                    notes.add(name + " 太大了，手机内存不够。");
                } catch (Exception e) {
                    String msg = e.getMessage();
                    notes.add(name + "：" + (msg != null ? msg : "这个文件读不了。"));
                }
            }
            final List<String> finalNotes = notes;
            runOnUiThread(new Runnable() { public void run() {
                setBusy(false);
                if (loaded.isEmpty()) {
                    status.setText(finalNotes.isEmpty()
                            ? "没选到能用的文件，再选一次试试。"
                            : finalNotes.get(0));
                    return;
                }
                docs.clear();
                manualStore.clear();
                docs.addAll(loaded);
                // font size chosen before the deck arrived still
                // drives its grid （大/特大 = fewer slides per sheet)
                slideFontGrid = selFont > FontScale.NORMAL
                        && FontScale.shouldUseSlideGrid(hasPptx(), selCols, selRows);
                StringBuilder sb = new StringBuilder();
                for (Doc d : loaded) {
                    if (sb.length() > 0) sb.append("、");
                    sb.append(d.name).append("（")
                            .append(FormatDetect.label(d.kind)).append("）");
                }
                fileSummary = sb.toString();
                if (!finalNotes.isEmpty()) toast(finalNotes.get(0));
                render();
            }});
        }});
    }

    private Doc loadOne(Uri uri, String name) throws Exception {
        byte[] data;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new Exception("这个文件读不了。");
            data = ZipPack.readAll(in, MAX_FILE);
        }
        String mime = null;
        try { mime = getContentResolver().getType(uri); } catch (Exception ignored) { }
        java.util.Set<String> zipEntries = null;
        if (data.length >= 2 && data[0] == 'P' && data[1] == 'K') {
            try {
                zipEntries = ZipPack.read(data).entries.keySet();
            } catch (Exception ignored) { }
        }
        FormatDetect.Kind kind = FormatDetect.detect(data, name, mime, zipEntries);
        Doc doc = new Doc();
        doc.name = name;
        doc.kind = kind;
        switch (kind) {
            case IMAGE:
                decodeImageDoc(doc, data);
                break;
            case PDF:
                doc.pdfUri = uri;
                try (ParcelFileDescriptor fd =
                             getContentResolver().openFileDescriptor(uri, "r")) {
                    if (fd == null) throw new Exception("这个 PDF 读不了。");
                    PdfRenderer renderer = new PdfRenderer(fd);
                    doc.pdfPages = renderer.getPageCount();
                    if (doc.pdfPages > 0) {
                        PdfRenderer.Page first = renderer.openPage(0);
                        if (first.getHeight() > 0)
                            doc.pdfAspect = first.getWidth() / (double) first.getHeight();
                        first.close();
                    }
                    renderer.close();
                }
                if (doc.pdfPages <= 0) throw new Exception("这个 PDF 里没有页面。");
                break;
            case PPTX:
                doc.deck = PptxParser.parse(data);
                break;
            case DOCX:
                doc.blocks = OfficeParsers.parseDocx(data);
                break;
            case XLSX:
                doc.blocks = OfficeParsers.parseXlsx(data);
                break;
            case TXT:
                doc.blocks = OfficeParsers.parseTxt(data);
                break;
            case OLD_OFFICE:
                throw new Exception("这个格式还打不开，让老师发 PDF 或新版文件（.pptx/.docx/.xlsx）。");
            case ARCHIVE:
                throw new Exception("这是压缩包，先解压，再选里面的文件。");
            default:
                throw new Exception("这个格式还打不开，让老师发 PDF、图片或新版文件。");
        }
        return doc;
    }

    private void decodeImageDoc(Doc doc, byte[] data) throws Exception {
        Bitmap bmp;
        if (TiffDecoder.isTiff(data)) {
            TiffDecoder.Image t = TiffDecoder.decode(data);
            bmp = Bitmap.createBitmap(t.argb, t.width, t.height, Bitmap.Config.ARGB_8888);
        } else {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
                throw new Exception("这张图读不了。");
            int sample = 1;
            while (bounds.outWidth / sample > 2800
                    || bounds.outHeight / sample > 16000
                    || (long) (bounds.outWidth / sample) * (bounds.outHeight / sample)
                            > 32000000L) {
                sample *= 2;
            }
            doc.sampled = sample > 1;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            bmp = BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (bmp == null) throw new Exception("这张图读不了。");
        }
        doc.image = bmp;
        doc.ink = rowInk(bmp);
    }

    private float[] rowInk(Bitmap bmp) {
        int sw = Math.min(200, bmp.getWidth());
        int sh = Math.max(1, Math.min(6000,
                Math.round(bmp.getHeight() * sw / (float) bmp.getWidth())));
        Bitmap small = Bitmap.createScaledBitmap(bmp, sw, sh, true);
        int[] px = new int[sw * sh];
        small.getPixels(px, 0, sw, 0, 0, sw, sh);
        if (small != bmp) small.recycle();
        float[] ink = new float[sh];
        for (int y = 0; y < sh; y++) {
            float s = 0;
            for (int x = 0; x < sw; x++) {
                int p = px[y * sw + x];
                int g = (Color.red(p) + Color.green(p) + Color.blue(p)) / 3;
                if (g < 225) s += 225 - g;
            }
            ink[y] = s;
        }
        return ink;
    }

    private void setBusy(boolean busy) {
        pickBtn.setEnabled(!busy);
        if (busy) { printBtn.setEnabled(false); pdfBtn.setEnabled(false); }
    }

    private List<PageRef> buildPages(Settings s) {
        List<PageRef> out = new ArrayList<>();
        double contentW = Slicer.PAGE_W - s.margin * 2;
        double contentH = Slicer.PAGE_H - s.margin * 2
                - (s.header.isEmpty() ? 0 : Slicer.HEADER_H);
        String desc = null;
        for (Doc doc : docs) {
            int units;
            double aspect;
            switch (doc.kind) {
                case IMAGE:
                    doc.slices = Slicer.slice(doc.image.getWidth(), doc.image.getHeight(),
                            doc.ink, s.scale, s.margin, s.overlap, !s.header.isEmpty());
                    units = doc.slices.size();
                    aspect = units > 0
                            ? doc.image.getWidth()
                                    / (double) Math.max(1, doc.slices.get(0)[1] - doc.slices.get(0)[0])
                            : 0.707;
                    break;
                case PDF:
                    units = doc.pdfPages;
                    aspect = doc.pdfAspect;
                    break;
                case PPTX:
                    units = doc.deck.slides.size();
                    aspect = doc.deck.slideW / doc.deck.slideH;
                    break;
                default:
                    doc.flowPages = FlowLayout.paginate(doc.blocks, contentW, contentH, s.scale);
                    for (int i = 0; i < doc.flowPages.size(); i++) out.add(new PageRef(doc, i));
                    continue;
            }
            int first = doc.kind == FormatDetect.Kind.PPTX
                    || doc.kind == FormatDetect.Kind.PDF
                    ? PrintRanges.firstUnitIndex(units, s.skipFirst) : 0;
            int[] grid = doc.kind == FormatDetect.Kind.PPTX && s.slideFontGrid
                    ? FontScale.slideGridFor(s.fontIdx)
                    : GridLayout.choose(aspect, contentW, contentH,
                            s.cols, s.rows, units - first);
            String d = grid[0] + "列×" + grid[1] + "行"
                    + (first > 0 ? "，不打封面" : "");
            desc = desc == null ? d : (desc.equals(d) ? desc : "多种排法");
            int perSheet = grid[0] * grid[1];
            for (int i = first; i < units; i += perSheet) {
                PageRef ref = new PageRef(doc, i, grid[0], grid[1]);
                ref.manual = DragLayout.copy(manualStore.get(manualKey(ref)));
                out.add(ref);
            }
        }
        gridDesc = desc != null ? desc : "";
        return out;
    }

    private static String manualKey(PageRef ref) {
        return System.identityHashCode(ref.doc) + ":" + ref.index
                + ":" + ref.cols + "x" + ref.rows;
    }

    /** How many whole-page units (slides/PDF pages/image slices) on a sheet. */
    private static int unitsOnPage(PageRef ref) {
        Doc doc = ref.doc;
        int total;
        switch (doc.kind) {
            case IMAGE: total = doc.slices == null ? 0 : doc.slices.size(); break;
            case PDF: total = doc.pdfPages; break;
            case PPTX: total = doc.deck.slides.size(); break;
            default: return 0; // flow docs: whole page, nothing to drag
        }
        return Math.max(0, Math.min(ref.cols * ref.rows, total - ref.index));
    }

    /** Drag button only on sheets made of blocks. A long image sliced
     *  one-per-page is whole-page content, so no button there; a single
     *  photo or a multi-slice grid sheet can be dragged. */
    private static boolean canDrag(PageRef ref) {
        if (unitsOnPage(ref) <= 0) return false;
        if (ref.doc.kind == FormatDetect.Kind.IMAGE
                && ref.cols * ref.rows == 1
                && ref.doc.slices != null && ref.doc.slices.size() > 1)
            return false;
        return true;
    }

    private void render() {
        if (docs.isEmpty()) return;
        if (previewOverlay != null) closePreview();
        final int token = ++renderToken;
        renderPending = true;
        final Settings s = settings();
        status.setText("正在自动排版…（字大小：" + FontScale.labelFor(s.fontIdx) + "）");
        bg.execute(new Runnable() { public void run() {
            List<PageRef> newPages;
            List<Bitmap> newPreviews = new ArrayList<>();
            try {
                newPages = buildPages(s);
                int previewW = PreviewMath.listPreviewWidth(newPages.size());
                for (PageRef ref : newPages)
                    newPreviews.add(renderA4(ref, s, previewW));
            } catch (OutOfMemoryError oom) {
                runOnUiThread(new Runnable() { public void run() {
                    if (token == renderToken) {
                        renderPending = false;
                        previewAfterRender = false;
                        status.setText("文件太大了排不动。把字大小调小，或分开选文件再试。");
                    }
                }});
                return;
            } catch (Exception e) {
                final String msg = e.getMessage();
                runOnUiThread(new Runnable() { public void run() {
                    if (token == renderToken) {
                        renderPending = false;
                        previewAfterRender = false;
                        status.setText(msg != null ? msg : "排版失败，换个文件试试。");
                    }
                }});
                return;
            }
            final List<PageRef> finalPages = newPages;
            runOnUiThread(new Runnable() { public void run() {
                if (token != renderToken) {
                    for (Bitmap b : newPreviews) b.recycle();
                    return;
                }
                for (Bitmap b : previews) b.recycle();
                for (Object[] d : deletedStack) ((Bitmap) d[2]).recycle();
                deletedStack.clear();
                previews.clear();
                previews.addAll(newPreviews);
                pages = finalPages;
                renderPending = false;
                showPreviews();
                printBtn.setEnabled(true);
                pdfBtn.setEnabled(true);
                if (previewAfterRender) {
                    previewAfterRender = false;
                    if (!previews.isEmpty()) openPreview(0);
                }
            }});
        }});
    }

    private void showPreviews() {
        previewBox.removeAllViews();
        for (int i = 0; i < previews.size(); i++) {
            final int idx = i;
            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            head.setPadding(0, dp(8), 0, dp(4));
            TextView n = new TextView(this);
            n.setText("第 " + (i + 1) + " / " + previews.size() + " 页");
            n.setTextSize(14);
            n.setTextColor(Color.DKGRAY);
            n.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            head.addView(n);
            Button zoom = new Button(this);
            zoom.setText("🔍 预览");
            zoom.setTextSize(13);
            zoom.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { openPreview(idx); }
            });
            head.addView(zoom);
            if (canDrag(pages.get(i))) {
                Button drag = new Button(this);
                drag.setText("✋ 拖动摆放");
                drag.setTextSize(13);
                drag.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { openDragEditor(idx); }
                });
                head.addView(drag);
            }
            Button del = new Button(this);
            del.setText("✕ 删这页");
            del.setTextSize(13);
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { deletePage(idx); }
            });
            head.addView(del);
            previewBox.addView(head);
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(previews.get(i));
            iv.setAdjustViewBounds(true);
            iv.setBackgroundColor(Color.WHITE);
            iv.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            iv.setContentDescription("第 " + (i + 1) + " 页预览，点开放大看");
            iv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { openPreview(idx); }
            });
            previewBox.addView(iv);
        }
        restoreDeletedBtn.setVisibility(deletedStack.isEmpty() ? View.GONE : View.VISIBLE);
        status.setText(previews.isEmpty()
                ? "页都删完了，点「恢复删掉的页」或重新选文件。"
                : "✅ 已排好 " + previews.size() + " 页"
                        + (gridDesc.isEmpty() ? "" : "（" + gridDesc + "）")
                        + "，字大小：" + FontScale.labelFor(selFont)
                        + "，点「🔍 看预览效果」看打印样子，点下面「打印」就行。(" + fileSummary + ")");
        printBtn.setEnabled(!previews.isEmpty());
        pdfBtn.setEnabled(!previews.isEmpty());
        if (previewBtn != null) previewBtn.setEnabled(!previews.isEmpty());
    }

    private void deletePage(int idx) {
        if (idx < 0 || idx >= previews.size()) return;
        deletedStack.add(new Object[]{idx, pages.remove(idx), previews.remove(idx)});
        showPreviews();
    }

    private void restoreDeleted() {
        if (deletedStack.isEmpty()) return;
        Object[] d = deletedStack.remove(deletedStack.size() - 1);
        int idx = Math.min((Integer) d[0], previews.size());
        pages.add(idx, (PageRef) d[1]);
        previews.add(idx, (Bitmap) d[2]);
        showPreviews();
    }

    /** Cell {x,y,w,h} for unit j in a cols x rows grid filling the sheet. */
    private static float[] cell(int j, int cols, int rows, float m, float top,
                                float contentW, float contentH, float gap) {
        float w = (contentW - gap * (cols - 1)) / cols;
        float h = (contentH - gap * (rows - 1)) / rows;
        return new float[]{m + (j % cols) * (w + gap),
                top + (j / cols) * (h + gap), w, h};
    }

    /** Render one A4 page bitmap at the given width
     *  (800 list preview / 1240 full-screen / 2480 = 300dpi print+PDF).
     *  Renders at PAGE_W and up also get
     *  clarity enhancement (darkened text/lines, contrast lift). */
    private Bitmap renderA4(PageRef ref, Settings s, int pageW) throws Exception {
        double ratio = pageW / (double) Slicer.PAGE_W;
        int pageH = (int) Math.round(Slicer.PAGE_H * ratio);
        Bitmap page = Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(page);
        c.drawColor(Color.WHITE);
        float m = (float) (s.margin * ratio);
        float headH = s.header.isEmpty() ? 0 : (float) (Slicer.HEADER_H * ratio);
        float contentW = pageW - m * 2;
        float contentH = pageH - m * 2 - headH;
        float top = m + headH;

        // draw straight onto the page (no second full-page bitmap: at
        // 300dpi that pair alone was ~70MB and risked OOM); black/white
        // and clarity filters are applied per element instead
        boolean enhance = pageW >= Slicer.PAGE_W;
        Canvas cc = c;
        Doc doc = ref.doc;
        switch (doc.kind) {
            case IMAGE: {
                float gap = (float) (24 * ratio);
                int pp = ref.cols * ref.rows;
                for (int j = 0; j < pp && ref.index + j < doc.slices.size(); j++) {
                    int[] slice = doc.slices.get(ref.index + j);
                    float[] cl = cell(j, ref.cols, ref.rows, m, top, contentW, contentH, gap);
                    float[] cellClip = cl.clone();
                    double[] tgt = manualRect(ref, j, cl, pageW, pageH);
                    if (tgt != null) cellClip = new float[]{(float) tgt[0],
                            (float) tgt[1], (float) tgt[2], (float) tgt[3]};
                    // 字大小 must really change the text width. Single
                    // photo: zoom the content about the cell centre.
                    // Long-image slice (auto cell or dragged rect):
                    // sliceRect — the old fit-clamp cancelled the level
                    // exactly, so 大/特大 printed the same size as 正常.
                    double aspect = doc.image.getWidth()
                            / (double) Math.max(1, slice[1] - slice[0]);
                    double[] box = tgt != null ? tgt
                            : new double[]{cl[0], cl[1], cl[2], cl[3]};
                    double[] f = (tgt == null && doc.slices.size() == 1)
                            ? FontScale.contentRect(box[0], box[1], box[2], box[3],
                                    aspect, s.scale)
                            : FontScale.sliceRect(box[0], box[1], box[2], box[3],
                                    aspect, s.scale);
                    float dx = (float) f[0], dy = (float) f[1];
                    double drawW = f[2], drawH = f[3];
                    cc.save();
                    cc.clipRect(cellClip[0], cellClip[1],
                            cellClip[0] + cellClip[2], cellClip[1] + cellClip[3]);
                    cc.drawBitmap(doc.image,
                            new Rect(0, slice[0], doc.image.getWidth(), slice[1]),
                            new RectF(dx, dy, dx + (float) drawW, dy + (float) drawH),
                            Renderer.bitmapPaint(s.bw, enhance));
                    cc.restore();
                }
                break;
            }
            case PDF: {
                float gap = (float) (24 * ratio);
                int pp = ref.cols * ref.rows;
                for (int j = 0; j < pp && ref.index + j < doc.pdfPages; j++) {
                    float[] cl = cell(j, ref.cols, ref.rows, m, top, contentW, contentH, gap);
                    double[] tgt = manualRect(ref, j, cl, pageW, pageH);
                    if (tgt != null)
                        cl = new float[]{(float) tgt[0], (float) tgt[1],
                                (float) tgt[2], (float) tgt[3]};
                    Bitmap pdfPage = renderPdfPage(doc, ref.index + j,
                            (int) (cl[2] * Math.max(1.0, s.scale)));
                    if (pdfPage != null) {
                        // 字大小 zooms the page content about the centre,
                        // clipped to its cell so neighbours stay clean
                        double[] f = FontScale.contentRect(cl[0], cl[1], cl[2], cl[3],
                                pdfPage.getWidth() / (double) pdfPage.getHeight(),
                                s.scale);
                        cc.save();
                        cc.clipRect(cl[0], cl[1], cl[0] + cl[2], cl[1] + cl[3]);
                        cc.drawBitmap(pdfPage, null,
                                new RectF((float) f[0], (float) f[1],
                                        (float) (f[0] + f[2]), (float) (f[1] + f[3])),
                                Renderer.bitmapPaint(s.bw, enhance));
                        cc.restore();
                        pdfPage.recycle();
                    }
                }
                break;
            }
            case PPTX: {
                float gap = (float) (24 * ratio);
                Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
                border.setStyle(Paint.Style.STROKE);
                border.setColor(Enhance.printColor(Color.rgb(192, 192, 192),
                        s.bw, enhance, true));
                border.setStrokeWidth(Math.max(1f, (float) ratio));
                int pp = ref.cols * ref.rows;
                for (int j = 0; j < pp
                        && ref.index + j < doc.deck.slides.size(); j++) {
                    float[] cl = cell(j, ref.cols, ref.rows, m, top, contentW, contentH, gap);
                    double[] tgt = manualRect(ref, j, cl, pageW, pageH);
                    if (tgt != null)
                        cl = new float[]{(float) tgt[0], (float) tgt[1],
                                (float) tgt[2], (float) tgt[3]};
                    Renderer.drawSlide(cc, doc.deck, doc.deck.slides.get(ref.index + j),
                            cl[0], cl[1], cl[2], cl[3], s.bw, enhance, s.scale);
                    double[] f = DragLayout.fitInside(
                            new double[]{cl[0], cl[1], cl[2], cl[3]},
                            doc.deck.slideW / doc.deck.slideH);
                    cc.drawRect((float) f[0], (float) f[1],
                            (float) (f[0] + f[2]), (float) (f[1] + f[3]), border);
                }
                break;
            }
            default: {
                Renderer.drawFlowPage(cc, doc.flowPages.get(ref.index),
                        m, top, contentW, (float) ratio, s.scale, s.bw, enhance);
                break;
            }
        }

        if (!s.header.isEmpty()) {
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setHinting(Paint.HINTING_ON);
            tp.setColor(Color.rgb(51, 51, 51));
            tp.setTextSize((float) (34 * ratio));
            tp.setTextAlign(Paint.Align.CENTER);
            c.drawText(s.header, pageW / 2f, m + (float) (40 * ratio), tp);
        }
        return page;
    }

    /** Manual drag rect for unit j in page pixels, or null for auto cell. */
    private static double[] manualRect(PageRef ref, int j, float[] cell,
                                       int pageW, int pageH) {
        if (ref.manual == null || j >= ref.manual.length || ref.manual[j] == null)
            return null;
        return DragLayout.toPixels(DragLayout.clamp(ref.manual[j]), pageW, pageH);
    }

    /** Auto-layout rects (page fractions) for the units on a sheet, using
     *  each unit's aspect. Mirrors renderA4's cell maths at full page size. */
    private double[][] autoRects(PageRef ref, Settings s, double[] aspects) {
        int n = aspects.length;
        double[][] out = new double[n][];
        float m = s.margin;
        float headH = s.header.isEmpty() ? 0 : Slicer.HEADER_H;
        float contentW = Slicer.PAGE_W - m * 2;
        float contentH = Slicer.PAGE_H - m * 2 - headH;
        float top = m + headH;
        for (int j = 0; j < n; j++) {
            float[] cl = cell(j, ref.cols, ref.rows, m, top, contentW, contentH, 24);
            double[] box = new double[]{cl[0], cl[1], cl[2], cl[3]};
            if (ref.doc.kind == FormatDetect.Kind.IMAGE && s.scale < 1.0) {
                // auto image draw shrinks by font scale; mirror it
                double[] f = DragLayout.fitInside(box, aspects[j]);
                double cx = f[0] + f[2] / 2, cy = f[1] + f[3] / 2;
                f = new double[]{cx - f[2] * s.scale / 2, cy - f[3] * s.scale / 2,
                        f[2] * s.scale, f[3] * s.scale};
                out[j] = frac(f);
            } else {
                out[j] = frac(DragLayout.fitInside(box, aspects[j]));
            }
        }
        return out;
    }

    private static double[] frac(double[] px) {
        return new double[]{px[0] / Slicer.PAGE_W, px[1] / Slicer.PAGE_H,
                px[2] / Slicer.PAGE_W, px[3] / Slicer.PAGE_H};
    }

    /** Bitmap of one unit (slide / PDF page / image slice) for the editor. */
    private Bitmap unitBitmap(PageRef ref, int j, int targetW, double fontScale) throws Exception {
        Doc doc = ref.doc;
        switch (doc.kind) {
            case PPTX: {
                int w = Math.max(80, targetW);
                int h = Math.max(45, (int) Math.round(w * doc.deck.slideH / doc.deck.slideW));
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                c.drawColor(Color.WHITE);
                Renderer.drawSlide(c, doc.deck, doc.deck.slides.get(ref.index + j),
                        0, 0, w, h, false, false, fontScale);
                Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
                border.setStyle(Paint.Style.STROKE);
                border.setColor(Color.rgb(192, 192, 192));
                c.drawRect(0, 0, w - 1, h - 1, border);
                return bmp;
            }
            case PDF:
                return renderPdfPage(doc, ref.index + j, targetW);
            case IMAGE: {
                int[] slice = doc.slices.get(ref.index + j);
                int sh = Math.max(1, slice[1] - slice[0]);
                int w = Math.max(80, Math.min(targetW, doc.image.getWidth()));
                int h = Math.max(20, (int) Math.round(w * sh
                        / (double) doc.image.getWidth()));
                if (h > 2400) { w = Math.max(40, w * 2400 / h); h = 2400; }
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                c.drawColor(Color.WHITE);
                c.drawBitmap(doc.image,
                        new Rect(0, slice[0], doc.image.getWidth(), slice[1]),
                        new RectF(0, 0, w, h), new Paint(Paint.FILTER_BITMAP_FLAG));
                return bmp;
            }
            default:
                return null;
        }
    }

    // ---------- full-screen preview ----------
    private LinearLayout previewOverlay;
    private ZoomView zoomView;
    private TextView previewTitle;
    private Button previewPrevBtn, previewNextBtn;
    private int previewIdx = -1;
    private Bitmap previewFullBmp; // hi-res page, owned here (list bitmaps are not)
    private volatile int previewToken = 0;

    private void openPreview(int idx) {
        if (idx < 0 || idx >= previews.size() || previewOverlay != null) return;
        previewOverlay = new LinearLayout(this);
        previewOverlay.setOrientation(LinearLayout.VERTICAL);
        previewOverlay.setBackgroundColor(Color.rgb(31, 41, 55));
        previewOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        previewTitle = new TextView(this);
        previewTitle.setTextSize(17);
        previewTitle.setTextColor(Color.WHITE);
        previewTitle.setGravity(Gravity.CENTER);
        previewTitle.setPadding(dp(10), dp(12), dp(10), dp(2));
        previewOverlay.addView(previewTitle);

        TextView hint = new TextView(this);
        hint.setText("左右滑翻页 · 双指或双击放大看字");
        hint.setTextSize(13);
        hint.setTextColor(Color.rgb(203, 213, 225));
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(10), 0, dp(10), dp(6));
        previewOverlay.addView(hint);

        zoomView = new ZoomView();
        zoomView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        previewOverlay.addView(zoomView);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(14));
        bar.setBackgroundColor(Color.WHITE);
        Button back = barButton("⬅️ 返回");
        previewPrevBtn = barButton("◀ 上一页");
        previewNextBtn = barButton("下一页 ▶");
        Button print = barButton("🖨️ 打印");
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closePreview(); }
        });
        previewPrevBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showPreviewPage(previewIdx - 1); }
        });
        previewNextBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showPreviewPage(previewIdx + 1); }
        });
        print.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { choosePrintScope(previewIdx); }
        });
        bar.addView(back);
        bar.addView(previewPrevBtn);
        bar.addView(previewNextBtn);
        bar.addView(print);
        previewOverlay.addView(bar);
        rootView.addView(previewOverlay);
        showPreviewPage(idx);
    }

    /** Show one page full-screen: list bitmap at once, then a hi-res
     *  render of the same PageRef/settings the print path uses (manual
     *  drag rects, grid, black/white, header all included). */
    private void showPreviewPage(int idx) {
        if (previewOverlay == null || previews.isEmpty()) return;
        idx = PreviewMath.clampPage(idx, previews.size());
        if (idx < 0) return;
        previewIdx = idx;
        previewTitle.setText("第 " + (idx + 1) + " 页 / 共 " + previews.size() + " 页");
        previewPrevBtn.setEnabled(idx > 0);
        previewNextBtn.setEnabled(idx < previews.size() - 1);
        if (previewFullBmp != null) { previewFullBmp.recycle(); previewFullBmp = null; }
        zoomView.setBitmap(previews.get(idx), true);
        final int token = ++previewToken;
        final PageRef ref = pages.get(idx);
        final Settings s = settings();
        bg.execute(new Runnable() { public void run() {
            Bitmap bmp = null;
            try { bmp = renderA4(ref, s, Slicer.PAGE_W); }
            catch (OutOfMemoryError oom) { bmp = null; }
            catch (Exception ignored) { bmp = null; }
            final Bitmap fb = bmp;
            runOnUiThread(new Runnable() { public void run() {
                if (fb == null) return;
                if (token != previewToken || previewOverlay == null) {
                    fb.recycle();
                    return;
                }
                previewFullBmp = fb;
                zoomView.setBitmap(fb, false); // keep current zoom/pan
            }});
        }});
    }

    private void closePreview() {
        if (previewOverlay == null) return;
        previewToken++;
        rootView.removeView(previewOverlay);
        previewOverlay = null;
        zoomView = null;
        previewTitle = null;
        previewPrevBtn = null;
        previewNextBtn = null;
        previewIdx = -1;
        if (previewFullBmp != null) { previewFullBmp.recycle(); previewFullBmp = null; }
    }

    /** One A4 page fitted to the screen; pinch / double-tap zoom,
     *  drag to pan while zoomed, swipe to turn the page at fit zoom. */
    private final class ZoomView extends View {
        private Bitmap bmp;
        private double zoom = 1.0;
        private double panX = 0, panY = 0;
        private float downX, downY, lastX, lastY;
        private double pinchStartDist = 0, pinchStartZoom = 1.0;
        private boolean pinching = false, swiped = false;
        private long lastTapTime = 0;
        private float lastTapX, lastTapY;

        ZoomView() { super(MainActivity.this); }

        void setBitmap(Bitmap b, boolean resetZoom) {
            bmp = b;
            if (resetZoom) { zoom = 1.0; panX = 0; panY = 0; }
            clampPanNow();
            invalidate();
        }

        private double[] fitted() {
            float pad = dp(10);
            return PreviewMath.fitSize(getWidth() - pad * 2, getHeight() - pad * 2,
                    Slicer.PAGE_W / (double) Slicer.PAGE_H);
        }

        private void clampPanNow() {
            double[] fit = fitted();
            double[] p = PreviewMath.clampPan(panX, panY,
                    getWidth(), getHeight(), fit[0], fit[1], zoom);
            panX = p[0];
            panY = p[1];
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            clampPanNow();
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            if (bmp == null || getWidth() == 0) return;
            double[] fit = fitted();
            double w = fit[0] * zoom, h = fit[1] * zoom;
            float left = (float) ((getWidth() - w) / 2 + panX);
            float top = (float) ((getHeight() - h) / 2 + panY);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(bmp, null,
                    new RectF(left, top, left + (float) w, top + (float) h), paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.rgb(148, 163, 184));
            paint.setStrokeWidth(dp(1));
            c.drawRect(left, top, left + (float) w, top + (float) h, paint);
        }

        private double dist(MotionEvent e) {
            double dx = e.getX(0) - e.getX(1), dy = e.getY(0) - e.getY(1);
            return Math.hypot(dx, dy);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    downX = lastX = e.getX();
                    downY = lastY = e.getY();
                    pinching = false;
                    swiped = false;
                    long now = e.getEventTime();
                    double tapDist = Math.hypot(e.getX() - lastTapX, e.getY() - lastTapY);
                    if (now - lastTapTime < 300 && tapDist < dp(48)) {
                        double nz = PreviewMath.doubleTapZoom(zoom);
                        if (nz > 1.0) {
                            // keep the tapped spot under the finger
                            double px = e.getX() - getWidth() / 2.0;
                            double py = e.getY() - getHeight() / 2.0;
                            panX = px * (1 - nz);
                            panY = py * (1 - nz);
                        } else {
                            panX = 0;
                            panY = 0;
                        }
                        zoom = nz;
                        clampPanNow();
                        lastTapTime = 0;
                        swiped = true; // this gesture must not also turn the page
                        invalidate();
                    } else {
                        lastTapTime = now;
                        lastTapX = e.getX();
                        lastTapY = e.getY();
                    }
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                case MotionEvent.ACTION_POINTER_DOWN: {
                    if (e.getPointerCount() >= 2) {
                        pinching = true;
                        swiped = true;
                        pinchStartDist = dist(e);
                        pinchStartZoom = zoom;
                    }
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (pinching && e.getPointerCount() >= 2) {
                        zoom = PreviewMath.pinchZoom(pinchStartZoom,
                                pinchStartDist, dist(e));
                        if (zoom <= 1.0) { panX = 0; panY = 0; }
                        clampPanNow();
                        invalidate();
                    } else if (e.getPointerCount() == 1 && zoom > 1.0) {
                        panX += e.getX() - lastX;
                        panY += e.getY() - lastY;
                        clampPanNow();
                        invalidate();
                    }
                    lastX = e.getX();
                    lastY = e.getY();
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP: {
                    pinching = false;
                    int keep = e.getActionIndex() == 0 ? 1 : 0;
                    if (keep < e.getPointerCount()) {
                        lastX = e.getX(keep);
                        lastY = e.getY(keep);
                        downX = lastX;
                        downY = lastY;
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    if (!swiped && zoom <= 1.0) {
                        int delta = PreviewMath.swipeDelta(
                                e.getX() - downX, e.getY() - downY);
                        if (delta != 0) showPreviewPage(previewIdx + delta);
                    }
                    pinching = false;
                    return true;
                }
                case MotionEvent.ACTION_CANCEL:
                    pinching = false;
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }
    }

    // ---------- drag editor ----------
    private LinearLayout dragOverlay;
    private DragView dragView;
    private int dragPageIdx = -1;
    private List<Bitmap> dragBitmaps;

    private void openDragEditor(final int idx) {
        if (idx < 0 || idx >= pages.size() || dragOverlay != null) return;
        final PageRef ref = pages.get(idx);
        final Settings s = settings();
        final int n = unitsOnPage(ref);
        if (n <= 0) return;
        status.setText("正在打开拖动摆放…");
        bg.execute(new Runnable() { public void run() {
            final List<Bitmap> bmps = new ArrayList<>();
            String error = null;
            try {
                for (int j = 0; j < n; j++) {
                    Bitmap b = unitBitmap(ref, j, 700, s.scale);
                    if (b == null) throw new Exception("这一块读不了。");
                    bmps.add(b);
                }
            } catch (Exception e) {
                error = "这一页打开拖动失败，先用自动排版打印。";
            }
            final String err = error;
            runOnUiThread(new Runnable() { public void run() {
                if (err != null) {
                    for (Bitmap b : bmps) b.recycle();
                    status.setText(err);
                    return;
                }
                showDragEditor(idx, ref, s, bmps);
            }});
        }});
    }

    private void showDragEditor(final int idx, final PageRef ref,
                                final Settings s, List<Bitmap> bmps) {
        dragPageIdx = idx;
        dragBitmaps = bmps;
        double[] aspects = new double[bmps.size()];
        for (int j = 0; j < bmps.size(); j++)
            aspects[j] = bmps.get(j).getWidth() / (double) bmps.get(j).getHeight();
        double[][] rects = (ref.manual != null && ref.manual.length == bmps.size())
                ? DragLayout.copy(ref.manual) : autoRects(ref, s, aspects);
        for (int j = 0; j < rects.length; j++) rects[j] = DragLayout.clamp(rects[j]);

        dragOverlay = new LinearLayout(this);
        dragOverlay.setOrientation(LinearLayout.VERTICAL);
        dragOverlay.setBackgroundColor(Color.rgb(246, 247, 249));
        dragOverlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView hint = new TextView(this);
        hint.setText("✋ 按住一块拖到想放的位置，选中后点下面放大/缩小");
        hint.setTextSize(16);
        hint.setTextColor(Color.BLACK);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(10), dp(12), dp(10), dp(6));
        dragOverlay.addView(hint);

        dragView = new DragView(bmps, rects, s.header);
        dragView.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        dragOverlay.addView(dragView);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(14));
        bar.setBackgroundColor(Color.WHITE);
        Button smaller = barButton("➖ 缩小");
        Button bigger = barButton("➕ 放大");
        Button cancel = barButton("取消");
        Button done = barButton("✅ 完成摆放");
        smaller.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { dragView.scaleSelected(0.9); }
        });
        bigger.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { dragView.scaleSelected(1.1); }
        });
        cancel.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeDragEditor(false); }
        });
        done.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { closeDragEditor(true); }
        });
        bar.addView(smaller);
        bar.addView(bigger);
        bar.addView(cancel);
        bar.addView(done);
        dragOverlay.addView(bar);
        rootView.addView(dragOverlay);
        status.setText("按住一块拖到想放的位置，拖好点「完成摆放」。");
    }

    private Button barButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setPadding(dp(4), dp(12), dp(4), dp(12));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    private void closeDragEditor(boolean commit) {
        if (dragOverlay == null) return;
        final int idx = dragPageIdx;
        double[][] rects = commit && dragView != null
                ? DragLayout.copy(dragView.rects) : null;
        rootView.removeView(dragOverlay);
        dragOverlay = null;
        dragView = null;
        dragPageIdx = -1;
        if (dragBitmaps != null) {
            for (Bitmap b : dragBitmaps) b.recycle();
            dragBitmaps = null;
        }
        if (!commit || rects == null || idx < 0 || idx >= pages.size()) {
            showPreviews();
            return;
        }
        final PageRef ref = pages.get(idx);
        ref.manual = rects;
        manualStore.put(manualKey(ref), DragLayout.copy(rects));
        final Settings s = settings();
        status.setText("正在按新位置重新排这一页…");
        bg.execute(new Runnable() { public void run() {
            Bitmap bmp = null;
            try { bmp = renderA4(ref, s, PREVIEW_W); } catch (Exception ignored) { }
            final Bitmap fb = bmp;
            runOnUiThread(new Runnable() { public void run() {
                if (fb != null && idx < previews.size()) {
                    previews.get(idx).recycle();
                    previews.set(idx, fb);
                }
                showPreviews();
                status.setText("✅ 这一页摆好了，点下面「打印」就按这个位置打。");
            }});
        }});
    }

    /** A4 sheet with draggable blocks. Rects are page fractions. */
    private final class DragView extends View {
        final List<Bitmap> bmps;
        final double[][] rects;
        final String header;
        int selected = -1;
        private float downX, downY;
        private double[] startRect;
        private boolean moved;

        DragView(List<Bitmap> bmps, double[][] rects, String header) {
            super(MainActivity.this);
            this.bmps = bmps;
            this.rects = rects;
            this.header = header;
        }

        /** Page rect {x,y,w,h} in view px, A4 aspect, centred with padding. */
        private float[] pageRect() {
            float pad = dp(12);
            float availW = getWidth() - pad * 2;
            float availH = getHeight() - pad * 2;
            float aspect = Slicer.PAGE_W / (float) Slicer.PAGE_H;
            float w = Math.min(availW, availH * aspect);
            float h = w / aspect;
            return new float[]{(getWidth() - w) / 2, (getHeight() - h) / 2, w, h};
        }

        void scaleSelected(double factor) {
            if (selected < 0) {
                toast("先点一下要放大缩小的那一块。");
                return;
            }
            rects[selected] = DragLayout.scale(rects[selected], factor);
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float[] pg = pageRect();
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            c.drawRect(pg[0], pg[1], pg[0] + pg[2], pg[1] + pg[3], paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.rgb(148, 163, 184));
            paint.setStrokeWidth(dp(1));
            c.drawRect(pg[0], pg[1], pg[0] + pg[2], pg[1] + pg[3], paint);
            if (header != null && !header.isEmpty()) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.rgb(51, 51, 51));
                paint.setTextSize(pg[2] * 34f / Slicer.PAGE_W);
                paint.setTextAlign(Paint.Align.CENTER);
                c.drawText(header, pg[0] + pg[2] / 2,
                        pg[1] + pg[3] * 88f / Slicer.PAGE_H, paint);
                paint.setTextAlign(Paint.Align.LEFT);
            }
            for (int j = 0; j < bmps.size(); j++) {
                double[] px = DragLayout.toPixels(rects[j], pg[2], pg[3]);
                RectF dst = new RectF(pg[0] + (float) px[0], pg[1] + (float) px[1],
                        pg[0] + (float) (px[0] + px[2]),
                        pg[1] + (float) (px[1] + px[3]));
                c.drawBitmap(bmps.get(j), null, dst, paint);
                if (j == selected) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setColor(Color.rgb(37, 99, 235));
                    paint.setStrokeWidth(dp(3));
                    c.drawRect(dst, paint);
                    paint.setStyle(Paint.Style.FILL);
                }
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float[] pg = pageRect();
            double fx = (e.getX() - pg[0]) / pg[2];
            double fy = (e.getY() - pg[1]) / pg[3];
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    int hit = DragLayout.hit(rects, fx, fy);
                    selected = hit;
                    moved = false;
                    if (hit >= 0) {
                        downX = e.getX();
                        downY = e.getY();
                        startRect = rects[hit].clone();
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (selected >= 0 && startRect != null) {
                        double dx = (e.getX() - downX) / pg[2];
                        double dy = (e.getY() - downY) / pg[3];
                        if (Math.abs(dx) > 0.002 || Math.abs(dy) > 0.002) moved = true;
                        rects[selected] = DragLayout.move(startRect, dx, dy);
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    startRect = null;
                    return true;
                }
                default:
                    return super.onTouchEvent(e);
            }
        }
    }

    private Bitmap renderPdfPage(Doc doc, int index, int targetW) throws Exception {
        ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(doc.pdfUri, "r");
        if (fd == null) return null;
        PdfRenderer renderer = new PdfRenderer(fd);
        try {
            PdfRenderer.Page page = renderer.openPage(index);
            double scale = targetW / (double) Math.max(1, page.getWidth());
            // cap near 300dpi A4 width; also cap height for tall pages
            int w = Math.max(50, Math.min(2600, (int) Math.round(page.getWidth() * scale)));
            int h = Math.max(50, (int) Math.round(page.getHeight() * (w / (double) page.getWidth())));
            if (h > 3600) { w = Math.max(50, w * 3600 / h); h = 3600; }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT);
            page.close();
            return bmp;
        } finally {
            renderer.close();
            fd.close();
        }
    }

    /** One page at 300dpi for print/PDF; falls back to 150dpi if the
     *  phone runs out of memory, so printing still works. Caller recycles. */
    private Bitmap renderPrintPage(PageRef ref, Settings s) throws Exception {
        try {
            return renderA4(ref, s, Slicer.PRINT_W);
        } catch (OutOfMemoryError oom) {
            System.gc();
            return renderA4(ref, s, Slicer.PAGE_W);
        }
    }

    /** Ask in-app which pages to print, then hand the system a
     *  document containing ONLY those pages. tai's Pantum preview
     *  auto-selects every page, and relying on ticking pages there
     *  (plus the framework re-asking for the same pages) repeated the
     *  same sheet. Choosing here makes the scope unambiguous: the
     *  system preview then shows exactly what will come out. */
    private void choosePrintScope(final int onlyHint) {
        if (pages.isEmpty()) { toast("先选作业文件。"); return; }
        if (printJobActive) { toast("打印页面已经打开了，在那个页面选打印机就行。"); return; }
        if (renderPending) { toast("正在按新设置排版，排好再点打印。"); return; }
        final int total = pages.size();
        if (total == 1) {
            startPrint(new ArrayList<>(pages), PrintRanges.scopeLabel(total, -1));
            return;
        }
        final int only = Math.max(0, Math.min(onlyHint, total - 1));
        CharSequence[] items = new CharSequence[]{
                "🖨️ 打印全部 " + total + " 页",
                "🖨️ 只打印第 " + (only + 1) + " 页",
                "取消"};
        new AlertDialog.Builder(this)
                .setTitle("打印哪几页？（一共 " + total + " 页）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 2) return;
                        int onlyIndex = which == 0 ? -1 : only;
                        List<PageRef> selected = new ArrayList<>();
                        for (int i : PrintRanges.selectedIndices(total, onlyIndex))
                            selected.add(pages.get(i));
                        startPrint(selected,
                                PrintRanges.scopeLabel(total, onlyIndex));
                    }
                })
                .show();
    }

    private void startPrint(List<PageRef> selectedPages, String scopeLabel) {
        if (selectedPages.isEmpty()) { toast("先选作业文件。"); return; }
        if (printJobActive) { toast("打印页面已经打开了，在那个页面选打印机就行。"); return; }
        if (renderPending) { toast("正在按新设置排版，排好再点打印。"); return; }
        PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
        if (pm == null) { toast("这台手机找不到打印服务，先存成 PDF 再用奔图 App 打印。"); return; }
        final List<PageRef> jobPages = new ArrayList<>(selectedPages);
        final Settings s = settings();
        final String docName = "作业打印-" + scopeLabel + ".pdf";
        PrintDocumentAdapter adapter = new PrintDocumentAdapter() {
            private boolean firstLayout = true;

            @Override public void onLayout(PrintAttributes oldA, PrintAttributes newA,
                                           CancellationSignal cancel,
                                           LayoutResultCallback cb, Bundle extras) {
                if (cancel.isCanceled()) { cb.onLayoutCancelled(); return; }
                PrintDocumentInfo info = new PrintDocumentInfo.Builder(docName)
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(jobPages.size())
                        .build();
                // Our A4 pages never reflow when the printer attributes
                // change, so only the first layout is a content change.
                // Reporting "changed" on every attribute change made
                // the framework discard its cached document and ask
                // for the same pages again and again.
                boolean changed = PrintRanges.contentChanged(firstLayout);
                firstLayout = false;
                cb.onLayoutFinished(info, changed);
            }

            @Override public void onWrite(final PageRange[] ranges,
                                          final ParcelFileDescriptor dest,
                                          final CancellationSignal cancel,
                                          final WriteResultCallback cb) {
                // Rendering 300dpi pages on the main thread can stall
                // the print UI; do the work on a worker thread and
                // finish this write exactly once.
                Thread worker = new Thread(new Runnable() {
                    public void run() { writePrintPages(ranges, dest, cancel, cb); }
                }, "homework-print-write");
                worker.setDaemon(true);
                worker.start();
            }

            private void writePrintPages(PageRange[] ranges,
                                         ParcelFileDescriptor dest,
                                         CancellationSignal cancel,
                                         WriteResultCallback cb) {
                // The system may call this several times (preview, then
                // the chosen pages, in segments). Write ONLY the
                // requested pages each time and report exactly those.
                List<int[]> requested = new ArrayList<>();
                if (ranges != null)
                    for (PageRange r : ranges)
                        requested.add(new int[]{r.getStart(), r.getEnd()});
                List<int[]> normalized = PrintRanges.normalize(requested, jobPages.size());
                List<Integer> toWrite = PrintRanges.pages(requested, jobPages.size());
                if (toWrite.isEmpty()) {
                    closeQuietly(dest);
                    cb.onWriteFailed("没有要打印的页，重新选一下页再打。");
                    return;
                }
                PdfDocument doc = new PdfDocument();
                String failure = null;
                boolean cancelled = false;
                try {
                    for (int n = 0; n < toWrite.size(); n++) {
                        if (cancel.isCanceled()) { cancelled = true; break; }
                        int sourcePage = toWrite.get(n);
                        // Page number is the SOURCE page index, as in
                        // Android's own print sample, so segmented
                        // writes still identify each page correctly.
                        PdfDocument.Page page = doc.startPage(
                                new PdfDocument.PageInfo.Builder(595, 842, sourcePage).create());
                        Bitmap full = null;
                        try {
                            full = renderPrintPage(jobPages.get(sourcePage), s);
                            page.getCanvas().drawBitmap(full, null,
                                    new RectF(0, 0, 595, 842),
                                    new Paint(Paint.FILTER_BITMAP_FLAG));
                        } finally {
                            // Finish the PDF page BEFORE recycling its
                            // bitmap. Recycling first let the native
                            // PDF writer reuse the freed image memory,
                            // and tai's Pantum repeated the first
                            // sheet instead of printing each page.
                            doc.finishPage(page);
                            if (full != null) full.recycle();
                        }
                    }
                    if (!cancelled && cancel.isCanceled()) cancelled = true;
                    if (!cancelled) {
                        FileOutputStream out =
                                new FileOutputStream(dest.getFileDescriptor());
                        doc.writeTo(out);
                        out.flush();
                    }
                } catch (OutOfMemoryError oom) {
                    failure = "文件太大了打不动，分开选文件再试。";
                } catch (Exception e) {
                    failure = "打印生成失败，先存成 PDF 再用奔图 App 打印。";
                } finally {
                    doc.close();
                    closeQuietly(dest);
                }
                if (cancelled) {
                    cb.onWriteCancelled();
                } else if (failure != null) {
                    cb.onWriteFailed(failure);
                } else {
                    PageRange[] written = new PageRange[normalized.size()];
                    for (int i = 0; i < normalized.size(); i++)
                        written[i] = new PageRange(normalized.get(i)[0], normalized.get(i)[1]);
                    cb.onWriteFinished(written);
                }
            }

            private void closeQuietly(ParcelFileDescriptor fd) {
                try { fd.close(); } catch (Exception ignored) {}
            }

            @Override public void onFinish() {
                printJobActive = false;
                runOnUiThread(new Runnable() { public void run() {
                    printBtn.setEnabled(!pages.isEmpty());
                }});
            }
        };
        PrintAttributes attrs = new PrintAttributes.Builder()
                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                .setResolution(new PrintAttributes.Resolution(
                        "300dpi", "300dpi", Slicer.PRINT_DPI, Slicer.PRINT_DPI))
                .setColorMode(s.bw ? PrintAttributes.COLOR_MODE_MONOCHROME
                        : PrintAttributes.COLOR_MODE_COLOR)
                .build();
        try {
            printJobActive = true;
            printBtn.setEnabled(false);
            pm.print("作业打印 " + scopeLabel, adapter, attrs);
            toast("在打印页面里选你的奔图打印机，份数保持 1，纸张选 A4。");
        } catch (Exception e) {
            printJobActive = false;
            printBtn.setEnabled(!pages.isEmpty());
            toast("打不开打印页面，先存成 PDF 再用奔图 App 打印。");
        }
    }

    private void startSavePdf() {
        if (pages.isEmpty()) { toast("先选作业文件。"); return; }
        Intent it = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        it.addCategory(Intent.CATEGORY_OPENABLE);
        it.setType("application/pdf");
        it.putExtra(Intent.EXTRA_TITLE, "作业打印.pdf");
        try {
            startActivityForResult(it, REQ_SAVE_PDF);
        } catch (Exception e) {
            toast("打不开保存页面，换个位置再试。");
        }
    }

    private void writePdf(final Uri uri) {
        status.setText("正在生成 PDF…");
        setBusy(true);
        final List<PageRef> jobPages = new ArrayList<>(pages);
        final Settings s = settings();
        bg.execute(new Runnable() { public void run() {
            String error = null;
            PdfDocument doc = new PdfDocument();
            try {
                for (int i = 0; i < jobPages.size(); i++) {
                    PdfDocument.Page page = doc.startPage(
                            new PdfDocument.PageInfo.Builder(595, 842, i).create());
                    Bitmap full = null;
                    try {
                        full = renderPrintPage(jobPages.get(i), s);
                        page.getCanvas().drawBitmap(full, null, new RectF(0, 0, 595, 842),
                                new Paint(Paint.FILTER_BITMAP_FLAG));
                    } finally {
                        // Finish before recycling (see print path):
                        // recycling first could repeat the first page.
                        doc.finishPage(page);
                        if (full != null) full.recycle();
                    }
                }
                try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException("no stream");
                    doc.writeTo(out);
                }
            } catch (OutOfMemoryError oom) {
                error = "文件太大了生成不了 PDF。分开选文件再试。";
            } catch (Exception e) {
                error = "PDF 保存失败，换个位置再试一次。";
            } finally {
                doc.close();
            }
            final String err = error;
            runOnUiThread(new Runnable() { public void run() {
                setBusy(false);
                printBtn.setEnabled(!pages.isEmpty());
                pdfBtn.setEnabled(!pages.isEmpty());
                if (err == null) {
                    status.setText("PDF 已保存，一共 " + jobPages.size()
                            + " 页。用奔图 App 打开就能打印。");
                    toast("PDF 保存好了。");
                } else {
                    status.setText(err);
                }
            }});
        }});
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    @Override public void onBackPressed() {
        if (previewOverlay != null) { closePreview(); return; }
        if (dragOverlay != null) { closeDragEditor(false); return; }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        renderToken++;
        bg.shutdownNow();
        super.onDestroy();
    }
}
